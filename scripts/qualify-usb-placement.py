"""Run the Mac/host CPU comparator with one or two authorized Android CPU workers over ADB."""
import argparse
from contextlib import ExitStack, contextmanager
import hashlib
import json
from pathlib import Path
import re
import secrets
import subprocess
import sys
import time
import uuid


class Phone:
    def __init__(self, serial):
        self.target = ['adb', '-s', serial] if serial else ['adb', '-d']
        self.model = self.adb('shell', 'getprop', 'ro.product.model')
        self.build = self.adb('shell', 'getprop', 'ro.build.fingerprint')
        self.abi = self.adb('shell', 'getprop', 'ro.product.cpu.abi')
        self.virtual = self.adb('shell', 'getprop', 'ro.kernel.qemu') == '1' or self.adb('shell', 'getprop', 'ro.boot.qemu') == '1'
        if self.abi not in {'arm64-v8a', 'x86_64'}:
            raise ValueError('The qualification supports arm64-v8a and x86_64')
        self.remote = '/data/local/tmp/meshlit-placement-' + uuid.uuid4().hex
        self.binary = self.remote + '/worker'

    def adb(self, *args):
        return subprocess.check_output([*self.target, *map(str, args)], timeout=60, text=True).strip()

    def battery(self):
        status = self.adb('shell', 'dumpsys battery')
        def reading(label):
            found = re.search(r'^\s*' + re.escape(label) + r':\s*(-?\d+)\s*$', status, re.MULTILINE)
            return int(found.group(1)) if found else None
        return {'hostMonotonicSeconds': time.monotonic(), 'vendorCurrentNowRaw': reading('current now'),
                'voltageMv': reading('voltage'), 'chargeCounterUah': reading('Charge counter'),
                'temperatureTenthsC': reading('temperature'), 'levelPercent': reading('level')}

    def snapshot(self):
        commands = {
            'battery': 'dumpsys battery | grep -E "powered:|temperature:|level:|voltage:"',
            'thermalStatus': 'dumpsys thermalservice | grep -m1 "Thermal Status" || true',
            'memory': 'cat /proc/meminfo | grep -E "^(MemTotal|MemAvailable):"'
        }
        if self.virtual:
            del commands['battery']
        return {name: self.adb('shell', cmd) for name, cmd in commands.items()}

    def interrupt(self):
        self.adb('shell', f'pid=$(cat {self.remote}/pid); if [ "$(readlink /proc/$pid/exe)" = "{self.binary}" ]; then kill -TERM "$pid"; fi')

    @contextmanager
    def worker(self, source, digest, log_path):
        with ExitStack() as cleanup:
            self.adb('shell','mkdir','-m','700',self.remote)
            cleanup.callback(self.adb,'shell','rm','-rf',self.remote)
            self.adb('push',source,self.binary)
            if self.adb('shell','sha256sum',self.binary).split()[0] != digest:
                raise ValueError('Installed phone binary differs from selected build')
            self.adb('shell','chmod','700',self.binary)
            port = 20000 + secrets.randbelow(20000)
            forward = self.adb('forward','tcp:0',f'tcp:{port}')
            cleanup.callback(self.adb,'forward','--remove','tcp:'+forward)
            log = cleanup.enter_context(log_path.open('w'))
            worker = subprocess.Popen([*self.target,'shell',
                f'echo $$ > {self.remote}/pid && exec {self.binary} -H 127.0.0.1 -p {port} -t 2 -d CPU'],
                stdout=log,stderr=subprocess.STDOUT)
            cleanup.callback(worker.wait, 10)
            cleanup.callback(self.interrupt)
            for _ in range(40):
                if worker.poll() is not None:
                    raise RuntimeError(f'{self.model} worker exited during startup')
                probe = subprocess.run([*self.target, 'shell', f'toybox nc -w 1 -q 1 127.0.0.1 {port} </dev/null'],
                                       capture_output=True, timeout=4)
                if probe.returncode == 0:
                    break
                time.sleep(.25)
            else:
                raise RuntimeError(f'{self.model} worker did not open its loopback port')
            yield forward


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--serial', help='ADB serial of the second worker, interrupted in a separate final request')
    parser.add_argument('--first-phone', help='ADB serial of the first worker. The default first worker runs on the host.')
    parser.add_argument('--model', required=True, type=Path)
    parser.add_argument('--sha256', required=True)
    parser.add_argument('--worker', required=True, type=Path)
    parser.add_argument('--output', required=True, type=Path)
    parser.add_argument('--first-worker', type=Path, help='Executable for the first Android worker when ABIs differ')
    parser.add_argument('--binary-dir', type=Path, help='Matching host comparator executables')
    parser.add_argument('--request-timeout', type=int, choices=range(10, 301), metavar='10..300', default=30)
    args = parser.parse_args()
    if args.first_worker and not args.first_phone:
        parser.error('--first-worker requires --first-phone')
    if args.first_phone and (not args.serial or args.first_phone == args.serial):
        parser.error('Specify two distinct authorized phone serials')
    phones = [Phone(serial) for serial in ([args.first_phone, args.serial] if args.first_phone else [args.serial])]
    args.output.mkdir(parents=True, exist_ok=False)
    sources = ([args.first_worker or args.worker, args.worker] if args.first_phone else [args.worker])
    digests = []
    for phone, source in zip(phones, sources):
        with source.open('rb') as stream:
            header = stream.read(20)
        machine = {'arm64-v8a': 183, 'x86_64': 62}[phone.abi]
        if header[:6] != b'\x7fELF\x02\x01' or int.from_bytes(header[18:20], 'little') != machine:
            parser.error(f'{source.name} does not match {phone.model} ABI {phone.abi}')
        digests.append(hashlib.sha256(source.read_bytes()).hexdigest())
    with ExitStack() as stack:
        ports = [stack.enter_context(phone.worker(sources[i],digests[i],args.output/f'phone-worker-{i}.log'))
                 for i,phone in enumerate(phones)]
        before = [phone.snapshot() for phone in phones]
        command = [sys.executable,Path(__file__).with_name('verify-pipeline-host.py'),'--model',args.model,
                   '--sha256',args.sha256,'--reference-kernels','--tokens','16','--profile-runs','2',
                   '--request-timeout',str(args.request_timeout),'--second-worker-port',ports[-1],'--test-worker-loss','--output',args.output]
        if args.binary_dir:
            command.extend(['--binary-dir', args.binary_dir])
        if len(ports) == 2:
            command.extend(['--first-worker-port',ports[0]])
        comparator = subprocess.Popen(command, stdout=subprocess.DEVNULL)
        try:
            samples = [[] for _ in phones]
            next_sample = 0
            deadline = time.monotonic() + max(400, 8 * args.request_timeout)
            while not (args.output/'interrupt-test-worker').exists():
                if comparator.poll() is not None or time.monotonic() > deadline:
                    raise RuntimeError('Did not reach the interruption point in a live request')
                if time.monotonic() >= next_sample:
                    for phone,history in zip(phones,samples):
                        if not phone.virtual:
                            history.append(phone.battery())
                    next_sample = time.monotonic() + 3
                time.sleep(.05)
            phones[-1].interrupt()
            code = comparator.wait(timeout=max(55, args.request_timeout + 25))
        finally:
            if comparator.poll() is None:
                comparator.terminate()
                comparator.wait(timeout=20)
        evidence = json.loads((args.output/'proof.json').read_text())
        evidence.update(transport='ADB to temporary loopback CPU workers',physical_phone_proof=all(not p.virtual for p in phones),
                        includesVirtualWorker=any(p.virtual for p in phones), interruptedPhone=phones[-1].model,
                        batteryScope='Only physical-device readings describe battery flow. Emulated battery values are excluded.')
        if len(set(digests)) == 1:
            evidence['phoneWorkerSha256'] = digests[0]
        evidence['phones'] = [dict(model=phone.model,abi=phone.abi,virtual=phone.virtual,workerSha256=digest,build=phone.build,before=initial,
                                   after=phone.snapshot(),batterySamples=history)
                              for phone,initial,history,digest in zip(phones,before,samples,digests)]
        (args.output/'phone.json').write_text(json.dumps(evidence,indent=2)+'\n')
        print([p.model for p in phones], evidence['identical_output'], evidence['two_remote_buffers'])
        return code


if __name__ == '__main__':
    sys.exit(main())
