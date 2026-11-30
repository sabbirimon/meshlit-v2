"""Meshlit host companion for a job assigned to an enrolled HyperL fleet provider."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import sqlite3

TERMINAL = {"SUCCEEDED", "FAILED", "CANCELLED", "UNCERTAIN"}


def request_digest(work):
    canonical = json.dumps(work, sort_keys=True, separators=(",", ":"), allow_nan=False)
    return hashlib.sha256(canonical.encode()).hexdigest()


class JobClient:
    """Persist intent before sending work. Only the provider may declare its outcome."""
    def __init__(self, database, authority, client):
        self.client = client
        self.authority = authority
        self.db = sqlite3.connect(database, timeout=60)
        self.db.row_factory = sqlite3.Row
        self.db.execute("""CREATE TABLE IF NOT EXISTS jobs (
            job TEXT PRIMARY KEY, authority TEXT NOT NULL, digest TEXT NOT NULL,
            stop INTEGER DEFAULT 0, receipt TEXT)""")

    def submit(self, job, work):
        digest = request_digest(work)
        # Reserve the key durably even if the submit response is lost.
        with self.db:
            self.db.execute(
                "INSERT OR IGNORE INTO jobs(job,authority,digest) VALUES(?,?,?)",
                (job, self.authority, digest))
            row = self._row(job)
            if row["digest"] != digest:
                raise ValueError("Job already assigned to different work")
        return self._sync(job, work)

    def _row(self, job):
        row = self.db.execute("SELECT * FROM jobs WHERE job=? AND authority=?",
                              (job, self.authority)).fetchone()
        if row is None:
            raise ValueError("Unknown job for this provider and tenant")
        return row

    def stop(self, job):
        with self.db:
            self._row(job)
            self.db.execute("UPDATE jobs SET stop=1 WHERE job=?", (job,))
        return self.status(job)

    def status(self, job):
        return self._sync(job, None)

    def _sync(self, job, submit):
        with self.db:
            # Serialize provider observations and publication across client processes.
            self.db.execute("BEGIN IMMEDIATE")
            row = self._row(job)
            previous = json.loads(row["receipt"]) if row["receipt"] else {}
            if previous.get("state") in TERMINAL:
                return previous
            observed = self.client.call("/v1/jobs/lookup", {"key": job})
            if observed is None and submit is not None and not row["stop"]:
                self.client.call("/v1/jobs/submit", {"jobs": [dict(submit, key=job)]})
                observed = self.client.call("/v1/jobs/lookup", {"key": job})
            if observed is None:
                return {"job": job, "state": "STOP_PENDING" if row["stop"] else "SUBMISSION_UNCONFIRMED"}
            if observed["request_sha256"] != row["digest"]:
                raise ValueError("Provider reports a different request for this job")
            if previous and (previous["provider_job"] != observed["id"] or
                             previous["attempt"] not in (None, observed["attempt_id"])):
                raise ValueError("Provider job or attempt identity changed")
            if row["stop"] and observed["state"] not in TERMINAL | {"CANCEL_REQUESTED"}:
                self.client.call("/v1/jobs/cancel", {"id": observed["id"]})
                observed = self.client.call("/v1/jobs/get", {"id": observed["id"]})
            receipt = {"job": job, "provider_job": observed["id"], "attempt": observed["attempt_id"],
                       "state": observed["state"], "result_sha256": observed["result_digest"]}
            self.db.execute("UPDATE jobs SET receipt=? WHERE job=?", (json.dumps(receipt), job))
            return receipt


def main():
    from hyperl.connections import client_tls
    from hyperl.fleet_service import FleetClient
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=["submit", "status", "stop"])
    parser.add_argument("--job", required=True, help="Stable Meshlit job ID")
    parser.add_argument("--database", required=True, type=Path)
    parser.add_argument("--provider", required=True, help="Approved HyperL fleet HTTPS origin")
    for name in ("certificate", "key", "ca"):
        parser.add_argument("--" + name, required=True, type=Path)
    parser.add_argument("--work", type=Path, help="JSON containing pool, profile and payload")
    args = parser.parse_args()
    if not (1 <= len(args.job) <= 128 and args.job.isascii() and args.job[0].isalnum()
            and all(c.isalnum() or c in "_.:-" for c in args.job)):
        parser.error("Invalid job ID")
    if (args.action == "submit") != bool(args.work):
        parser.error("Supply --work for submit only")
    authority = request_digest([args.provider, hashlib.sha256(args.certificate.read_bytes()).hexdigest(),
                                hashlib.sha256(args.ca.read_bytes()).hexdigest()])
    os.umask(0o077)
    client = FleetClient(args.provider, client_tls(args.certificate, args.key, args.ca))
    jobs = JobClient(args.database, authority, client)
    try:
        if args.work:
            with args.work.open("rb") as stream:
                raw = stream.read(65537)
            if len(raw) > 65536:
                parser.error("Work exceeds 64 KiB")
            work = json.loads(raw)
            if set(work) != {"pool", "profile", "payload"}:
                parser.error("Expected pool, profile and payload")
            receipt = jobs.submit(args.job, work)
        else:
            receipt = jobs.stop(args.job) if args.action == "stop" else jobs.status(args.job)
        print(json.dumps(receipt))
    finally:
        jobs.db.close()


if __name__ == "__main__":
    main()
