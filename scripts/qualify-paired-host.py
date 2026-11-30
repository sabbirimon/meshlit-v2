"""Use one authorized USB phone as coordinator for two capped worker processes on this host."""
import argparse
from contextlib import ExitStack
import hashlib
import json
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
    return subprocess.run(['adb', '-d', *args], check=True, timeout=kwargs.pop('timeout', 60), **kwargs)


def close_worker(process):
    if process.poll() is None:
        process.send_signal(signal.SIGINT)
        try:
            process.wait(timeout=8)
        except subprocess.TimeoutExpired:
            process.kill()
            process.wait()


def start_peer(stack, directory, worker):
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
        probe.bind(('127.0.0.1', 0))
        port = probe.getsockname()[1]
    process = subprocess.Popen([
        sys.executable, ROOT / 'companions/pipeline/worker.py', '--native', worker,
        '--certificate', cert, '--key', key, '--token-file', token_path,
        '--node-id', str(uuid.uuid4()), '--bind', '127.0.0.1', '--port', str(port),
        '--memory-budget-mb', '1536', '--threads', '2', '--workdir', directory,
    ], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    stack.callback(close_worker, process)
    deadline = time.monotonic() + 15
    while True:
        if process.poll() is not None or time.monotonic() >= deadline:
            raise RuntimeError('Verified host worker did not start')
        try:
            with socket.create_connection(('127.0.0.1', port), .5):
                break
        except OSError:
            time.sleep(.1)
    forwarded = adb('reverse', 'tcp:0', f'tcp:{port}', capture_output=True, text=True).stdout.strip()
    stack.callback(adb, 'reverse', '--remove', 'tcp:' + forwarded)
    return dict(host='127.0.0.1', port=int(forwarded), fingerprint=hashlib.sha256(der).hexdigest(), token=token)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--worker', type=Path, default=ROOT / 'build/pipeline-host/bin/ggml-rpc-server')
    parser.add_argument('--test-package', default=APP + '.test')
    parser.add_argument('--workers', type=int, choices=(1, 2), default=2,
                        help='One worker also requires space for layers on the phone.')
    args = parser.parse_args()
    with ExitStack() as stack:
        peers = [start_peer(stack, Path(stack.enter_context(tempfile.TemporaryDirectory())), args.worker.resolve())
                 for _ in range(args.workers)]
        # noclobber keeps an existing operator-provided test fixture intact.
        adb('shell', '-T', 'run-as', APP, 'sh', '-c', f"'umask 077; set -C; cat > {FIXTURE}'",
            input=json.dumps(peers).encode())
        stack.callback(adb, 'shell', 'run-as', APP, 'rm', '-f', FIXTURE)
        result = adb('shell', 'am', 'instrument', '-w', '-e', 'class',
                     'com.meshlit.pipeline.PairedHostDeviceTest',
                     args.test_package + '/androidx.test.runner.AndroidJUnitRunner',
                     capture_output=True, text=True, timeout=405).stdout
        print(result)
        if 'OK (1 test)' not in result or 'INSTRUMENTATION_FAILED' in result:
            raise SystemExit(1)


if __name__ == '__main__':
    main()
