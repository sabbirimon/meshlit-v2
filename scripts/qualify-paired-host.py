"""Use one authorized USB phone as coordinator for two capped worker processes on this host."""
import argparse
from contextlib import ExitStack
import hashlib
import ipaddress
import json
import os
from pathlib import Path
import secrets
import signal
import socket
import subprocess
import sys
import tempfile
import time
import uuid

ROOT = Path(__file__).resolve().parents[1]
APP = 'com.meshlit.debug'
FIXTURE = 'cache/paired-host-test.json'


def adb(*args, **kwargs):
    return subprocess.run(['adb', *([] if os.environ.get('ANDROID_SERIAL') else ['-d']), *args], check=kwargs.pop('check', True), timeout=kwargs.pop('timeout', 60), **kwargs)


def close_worker(process):
    if process.poll() is None:
        process.send_signal(signal.SIGINT)
        try:
            process.wait(timeout=8)
        except subprocess.TimeoutExpired:
            process.kill()
            process.wait()


def start_peer(stack, directory, worker, host):
    token = secrets.token_hex(32)
    token_path = directory / 'token'
    token_path.write_text(token)
    token_path.chmod(0o600)
    cert, key = directory / 'cert', directory / 'key'
    subprocess.run(['openssl', 'req', '-x509', '-newkey', 'rsa:2048', '-nodes', '-days', '1',
                    '-subj', '/CN=meshlit-usb-qualification', '-keyout', key, '-out', cert],
                   check=True, capture_output=True)
    der = subprocess.check_output(['openssl', 'x509', '-in', cert, '-outform', 'DER'])
    with socket.socket() as probe:
        probe.bind((host, 0))
        port = probe.getsockname()[1]
    process = subprocess.Popen([
        sys.executable, ROOT / 'companions/pipeline/worker.py', '--native', worker,
        '--certificate', cert, '--key', key, '--token-file', token_path,
        '--node-id', str(uuid.uuid4()), '--bind', host, '--port', str(port),
        '--memory-budget-mb', '1536', '--threads', '2', '--workdir', directory,
    ], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    stack.callback(close_worker, process)
    deadline = time.monotonic() + 15
    while True:
        if process.poll() is not None or time.monotonic() >= deadline:
            raise RuntimeError('Verified host worker did not start')
        try:
            with socket.create_connection((host, port), .5):
                break
        except OSError:
            time.sleep(.1)
    if host != '127.0.0.1':
        return dict(host=host, port=port, fingerprint=hashlib.sha256(der).hexdigest(), token=token)
    forwarded = adb('reverse', 'tcp:0', f'tcp:{port}', capture_output=True, text=True).stdout.strip()
    stack.callback(adb, 'reverse', '--remove', 'tcp:' + forwarded, check=False)
    return dict(host='127.0.0.1', port=int(forwarded), fingerprint=hashlib.sha256(der).hexdigest(), token=token)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--worker', type=Path, default=ROOT / 'build/pipeline-host/bin/ggml-rpc-server')
    parser.add_argument('--test-package', default=APP + '.test')
    parser.add_argument('--workers', type=int, choices=(1, 2), default=2,
                        help='One worker also requires space for layers on the phone.')
    parser.add_argument('--host-address', default='127.0.0.1',
                        help='Optional private IPv4 address on this host, reachable from the approved phone over LAN.')
    parser.add_argument('--serial', help='ADB serial of the approved coordinator')
    args = parser.parse_args()
    if args.serial:
        os.environ['ANDROID_SERIAL'] = args.serial
    addr = ipaddress.IPv4Address(args.host_address)
    if not any(addr in ipaddress.ip_network(net) for net in ('10.0.0.0/8','172.16.0.0/12','192.168.0.0/16')) and args.host_address != '127.0.0.1':
        parser.error('Select a private LAN address or the default loopback')
    with ExitStack() as stack:
        peers = [start_peer(stack, Path(stack.enter_context(tempfile.TemporaryDirectory())), args.worker.resolve(), args.host_address)
                 for _ in range(args.workers)]
        # noclobber keeps an existing operator-provided test fixture intact.
        adb('shell', '-T', 'run-as', APP, 'sh', '-c', f"'umask 077; set -C; cat > {FIXTURE}'",
            input=json.dumps(peers).encode())
        stack.callback(adb, 'shell', 'run-as', APP, 'rm', '-f', FIXTURE)
        result = adb('shell', 'am', 'instrument', '-w', '-e', 'class',
                     'com.meshlit.pipeline.PairedHostDeviceTest',
                     args.test_package + '/androidx.test.runner.AndroidJUnitRunner',
                     capture_output=True, text=True, timeout=405, check=False)
        print(result.stdout)
        if result.returncode or 'OK (1 test)' not in result.stdout or 'INSTRUMENTATION_FAILED' in result.stdout:
            print(result.stderr, file=sys.stderr)
            raise SystemExit(1)


if __name__ == '__main__':
    main()
