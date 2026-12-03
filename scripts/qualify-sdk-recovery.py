"""Reconcile a persisted SDK job through a freshly paired relay after all three apps restart."""
import argparse
from contextlib import ExitStack
import json
from pathlib import Path
import runpy

qa = runpy.run_path(str(Path(__file__).with_name('qualify-android-sdk.py')))
adb, instrument, wait = (qa[n] for n in ('adb','instrument','wait_for_file'))
worker, sample = qa['WORKER'], qa['SAMPLE']


def run(terminal, relay):
    def marker(device, package, name, command,*args):
        return adb(device,'shell','run-as',package,command,*args,'cache/'+name,check=True).stdout.strip()
    def write(device, package, name, value):
        adb(device,'shell',f"run-as {package} sh -c 'umask 077; cat >cache/{name}'",input=json.dumps(value),check=True)
    with ExitStack() as stack:
        forward=adb(terminal,'forward','tcp:0','tcp:50551',check=True).stdout.strip()
        stack.callback(adb,terminal,'forward','--remove','tcp:'+forward)
        port=adb(relay,'reverse','tcp:0','tcp:'+forward,check=True).stdout.strip()
        stack.callback(adb,relay,'reverse','--remove','tcp:'+port)
        for device,pkg,names in [(terminal,worker,['sdk-qualification-peer.json','sdk-qualification-stop']),
                (relay,worker,['sdk-qualification-peer.json','sdk-qualification-stop','sdk-qualification-downstream.json']),
                (relay,sample,['qa-worker.json'])]:
            for name in names:
                if adb(device,'shell','run-as',pkg,'test','-e','cache/'+name).returncode==0:
                    raise RuntimeError('Existing qualification marker '+name)
                stack.callback(marker,device,pkg,name,'rm','-f')
        receipts=[]
        for phase in ['send','recover']:
            with ExitStack() as participants:
                providers=[]
                grant=None
                direct=None
                for device in [terminal,relay]:
                    if grant: write(device,worker,'sdk-qualification-downstream.json',grant)
                    proc=instrument(device,worker,'com.meshlit.pipeline.SdkWorkerDeviceTest','-e','sdkQualification','enabled',
                                    '-e','asRelay','yes' if device==relay else 'no')
                    providers.append(proc)
                    def stop(p,serial):
                        if p.poll() is None:
                            marker(serial,worker,'sdk-qualification-stop','touch')
                        p.wait(timeout=140)
                    participants.callback(stop,proc,device)
                    wait(device,worker,'sdk-qualification-peer.json',proc,100)
                    grant=json.loads(marker(device,worker,'sdk-qualification-peer.json','cat'))
                    grant['port']=50551 if device==relay else int(port)
                    if device==terminal: direct=dict(grant)
                write(relay,sample,'qa-worker.json',dict(grant,direct=direct))
                consumer=instrument(relay,sample,'com.meshlit.sample.RecoveryTest','-e','phase',phase)
                log=consumer.communicate(timeout=85)[0]
                if 'OK (1 test)' not in log: raise RuntimeError(log[-3000:])
            for p in providers:
                log=p.communicate()[0]
                if 'OK (1 test)' not in log: raise RuntimeError(log[-3000:])
            receipts.append(dict(phase=phase,providerAndRelayPassed=True,consumerPassed=True))
        return dict(terminal=adb(terminal,'shell','getprop','ro.product.model').stdout.strip(),
                    relayAndConsumer=adb(relay,'shell','getprop','ro.product.model').stdout.strip(),
                    recipes=['ADD','MULTIPLY','RELU','WEIGHTED_RELU','DOT','SUM','POSITIVE_SUM','SQUARED_NORM'],
                    dotResult=[16],phases=receipts,transport='Pinned TLS via approved relay and private ADB forwarding')

if __name__=='__main__':
    p=argparse.ArgumentParser(description=__doc__)
    for name in ('terminal','relay','output'): p.add_argument('--'+name,required=True)
    a=p.parse_args()
    if a.terminal==a.relay:p.error('Use distinct Android devices')
    Path(a.output).write_text(json.dumps(run(a.terminal,a.relay),indent=2)+'\n')
