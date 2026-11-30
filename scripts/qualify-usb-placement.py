"""Run the streaming comparator with a locally built CPU worker on one authorized USB phone."""
import argparse
import hashlib
import json
from pathlib import Path
import secrets
import subprocess
import sys
import time
import uuid

p = argparse.ArgumentParser(description=__doc__)
p.add_argument('--model', required=True, type=Path)
p.add_argument('--sha256', required=True)
p.add_argument('--worker', required=True, type=Path)
p.add_argument('--output', required=True, type=Path)
args = p.parse_args()
args.output.mkdir(parents=True,exist_ok=False)
def adb(*argv):
    return subprocess.check_output(['adb','-d',*map(str,argv)],timeout=60,text=True).strip()
def snapshot():
    return {name:adb('shell',cmd) for name,cmd in {
        'battery':'dumpsys battery | grep -E "powered:|temperature:|level:|voltage:"',
        'batteryCurrentUa':'cat /sys/class/power_supply/battery/current_now 2>/dev/null || true',
        'thermalStatus':'dumpsys thermalservice | grep -m1 "Thermal Status" || true',
        'memory':'cat /proc/meminfo | grep -E "^(MemTotal|MemAvailable):"'}.items()}
model = adb('shell','getprop','ro.product.model')
abi = adb('shell','getprop','ro.product.cpu.abi')
if abi != 'arm64-v8a': raise ValueError('An authorized ARM64 phone is required')
remote = '/data/local/tmp/meshlit-placement-'+uuid.uuid4().hex
port = 20000+secrets.randbelow(20000)
forward = worker = None
adb('shell','mkdir','-m','700',remote)
try:
    binary = remote+'/worker'
    adb('push',args.worker,binary)
    digest = hashlib.sha256(args.worker.read_bytes()).hexdigest()
    assert adb('shell','sha256sum',binary).split()[0] == digest
    adb('shell','chmod','700',binary)
    forward = adb('forward','tcp:0','tcp:'+str(port))
    with (args.output/'phone-worker.log').open('w') as log:
        worker = subprocess.Popen(['adb','-d','shell',
            f'echo $$ > {remote}/pid && exec {binary} -H 127.0.0.1 -p {port} -t 2 -d CPU'],stdout=log,stderr=subprocess.STDOUT)
        for _ in range(40):
            if worker.poll() is not None: raise RuntimeError('Phone CPU worker exited')
            if subprocess.run(['adb', '-d', 'shell', f'toybox nc -w 1 -q 1 127.0.0.1 {port} </dev/null'],
                              stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=4).returncode == 0:
                break
            time.sleep(.25)
        else:
            raise RuntimeError('Phone worker did not open its loopback port')
        before = snapshot()
        comparator = subprocess.Popen([sys.executable,Path(__file__).with_name('verify-pipeline-host.py'),'--model',args.model,
            '--sha256',args.sha256,'--reference-kernels','--tokens','16','--profile-runs','2',
            '--second-worker-port',forward,'--test-worker-loss','--output',args.output],stdout=subprocess.DEVNULL)
        try:
            deadline = time.monotonic()+360
            while not (args.output/'interrupt-test-worker').exists():
                if comparator.poll() is not None or time.monotonic() > deadline:
                    raise RuntimeError('Did not reach the interruption point in a live request')
                time.sleep(.05)
            after = snapshot()
            adb('shell',f'pid=$(cat {remote}/pid); test "$(readlink /proc/$pid/exe)" = "{binary}" && kill -TERM "$pid"')
            worker.wait(timeout=10)
            code = comparator.wait(timeout=45)
            if not (args.output/'proof.json').is_file():
                raise RuntimeError('Comparator did not record the interrupted generation')
        finally:
            if comparator.poll() is None:
                comparator.terminate()
                comparator.wait(timeout=10)
        evidence = json.loads((args.output/'proof.json').read_text())
        evidence.update(phone=model,phoneAbi=abi,phoneBuild=adb('shell','getprop','ro.build.fingerprint'),
            phoneWorkerSha256=digest,transport='ADB USB to temporary loopback CPU worker',before=before,after=after,
            physical_phone_proof=True)
        (args.output/'phone.json').write_text(json.dumps(evidence,indent=2)+'\n')
        print(model, evidence['identical_output'], evidence['two_remote_buffers'])
        if code:
            raise RuntimeError('Physical comparison failed; recorded both routes and worker-loss result')
finally:
    if forward: adb('forward','--remove','tcp:'+forward)
    if worker is not None:
        adb('shell',f'pid=$(cat {remote}/pid); if [ "$(readlink /proc/$pid/exe)" = "{remote}/worker" ]; then kill -TERM "$pid"; fi')
        worker.terminate()
        worker.wait(timeout=10)
    adb('shell','rm','-rf',remote)
