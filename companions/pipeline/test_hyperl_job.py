"""Cross-product test. HYPERL_SOURCE selects a developer checkout with the matching API."""
import asyncio
import dataclasses
import os
from pathlib import Path
import sys
import tempfile
import unittest
from hyperl_job import JobClient


@unittest.skipUnless(os.environ.get("HYPERL_SOURCE"), "requires the HyperL fleet SDK test fixtures")
class RecoveryTest(unittest.IsolatedAsyncioTestCase):
    async def test_lost_reply_restart_stop_and_worker_loss(self):
        root = Path(os.environ["HYPERL_SOURCE"])
        sys.path[:0] = [str(root / "python"), str(root / "scripts")]
        from hyperl.connections import client_tls, server_tls
        from hyperl.fleet_service import FleetClient, FleetService
        from hyperl.scheduler import Cell, FleetScheduler
        from tls_fixtures import certificates
        with tempfile.TemporaryDirectory() as temp:
            folder = Path(temp)
            certs = await asyncio.to_thread(certificates, folder)
            scheduler = FleetScheduler(folder / "provider.db", audit_key=b"x"*32)
            scheduler.register_profile("model", "0"*64, "llama.cpp")
            cell = Cell("cell-a", "instance", 1, ("pool",), ("model",))
            scheduler.register(cell)
            service = await FleetService(scheduler, server_tls(*certs["server"])).start()
            origin = f"https://127.0.0.1:{service.port}"
            tenant = FleetClient(origin, client_tls(*certs["tenant:tenant-a"]))
            agent = FleetClient(origin, client_tls(*certs["cell:cell-a"]))
            class LostReply:
                def call(self, path, body):
                    result = tenant.call(path, body)
                    if path.endswith("/submit"):
                        raise ConnectionError("Disconnected after provider committed")
                    return result
            async def client(command, *args, transport=tenant):
                def invoke():
                    jobs = JobClient(folder / "meshlit.db", origin, transport)
                    try:
                        return getattr(jobs,command)(*args)
                    finally:
                        jobs.db.close()
                return await asyncio.to_thread(invoke)
            async def worker(path, **body):
                return await asyncio.to_thread(agent.call, "/v1/"+path, body)
            async def claim():
                await worker("cells/heartbeat",cell=dataclasses.asdict(cell))
                r = await worker("cells/claim",cell=cell.id,instance=cell.instance,epoch=1)
                await worker("jobs/start",receipt=r)
                return r
            work = dict(pool="pool",profile="model",payload={"prompt":"fixture"})
            try:
                with self.assertRaises(ConnectionError):
                    await client("submit","lost",work,transport=LostReply())
                # Every client call opens a fresh on-disk Meshlit job store.
                ready = await client("status","lost")
                self.assertEqual(ready["state"],"READY")
                self.assertEqual(ready,await client("submit","lost",work))
                with self.assertRaises(ValueError):
                    await client("submit","lost",dict(work,payload={"prompt":"changed"}))
                first = await claim()
                running = await client("status","lost")
                self.assertEqual(running["provider_job"],ready["provider_job"])
                self.assertTrue(running["attempt"])
                self.assertEqual((await client("stop","lost"))["state"],"CANCEL_REQUESTED")
                with self.assertRaises(RuntimeError):
                    await worker("jobs/finish",receipt=first,result={"model_sha256":"0"*64},state="SUCCEEDED")
                await worker("jobs/finish",receipt=first,result={},state="CANCELLED")
                terminal = await client("status","lost")
                self.assertEqual(terminal["state"],"CANCELLED")
                self.assertEqual(terminal,await client("status","lost"))
                await client("submit","expired",work)
                second = await claim()
                scheduler.expire(now=second["expires_ms"]+1)
                self.assertEqual((await client("status","expired"))["state"],"UNCERTAIN")
                with self.assertRaises(RuntimeError):
                    await worker("jobs/finish",receipt=second,result={},state="FAILED")
                self.assertEqual(scheduler.db.execute("SELECT COUNT(*) FROM jobs").fetchone()[0],2)
            finally:
                await service.close()
                scheduler.close()
