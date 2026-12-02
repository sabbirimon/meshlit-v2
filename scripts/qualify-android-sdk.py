"""Drive an installed SDK consumer and an independently installed Meshlit worker through private ADB forwards."""
import argparse
from contextlib import ExitStack
import json
from pathlib import Path
import subprocess
import time

WORKER = 'com.meshlit.v2.debug'
SAMPLE = 'com.meshlit.sample'
RUNNER = '/androidx.test.runner.AndroidJUnitRunner'


def adb(serial, *args, **kwargs):
    return subprocess.run(['adb', '-s', serial, *args], text=True, capture_output=True, timeout=30, **kwargs)


def wait_for_file(serial, package, name, process, timeout):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        if adb(serial, 'shell', 'run-as', package, 'test', '-f', 'cache/' + name).returncode == 0:
            return
        if process.poll() is not None:
            raise RuntimeError(process.stdout.read()[-2000:])
        time.sleep(.1)
    raise TimeoutError('Device did not reach ' + name)


def instrument(serial, package, cls, *args):
    return subprocess.Popen(['adb', '-s', serial, 'shell', 'am', 'instrument', '-w', '-e', 'class', cls,
                             *args, package + '.test' + RUNNER], stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--consumer', required=True)
    parser.add_argument('--worker', required=True)
    parser.add_argument('--output', required=True, type=Path)
    args = parser.parse_args()
    if args.consumer == args.worker:
        parser.error('Choose distinct Android instances')
    with ExitStack() as stack:
        for package, serial, names in [(SAMPLE, args.consumer, ['qa-worker.json','ready-to-interrupt','interrupted','sdk-qualified-result.json']),
                                       (WORKER, args.worker, ['sdk-qualification-stop','sdk-qualification-peer.json'])]:
            for name in names:
                if adb(serial, 'shell', 'run-as', package, 'test', '-f', 'cache/'+name).returncode == 0:
                    raise RuntimeError('Existing qualification session or marker: '+name)
                stack.callback(adb, serial, 'shell', 'run-as', package, 'rm', '-f', 'cache/'+name)
        forward = adb(args.worker, 'forward','tcp:0','tcp:50551', check=True).stdout.strip()
        stack.callback(adb, args.worker, 'forward','--remove','tcp:'+forward)
        port = adb(args.consumer, 'reverse','tcp:0','tcp:'+forward, check=True).stdout.strip()
        stack.callback(adb, args.consumer, 'reverse','--remove','tcp:'+port)
        worker = instrument(args.worker,WORKER,'com.meshlit.pipeline.SdkWorkerDeviceTest','-e','sdkQualification','enabled')
        def stop_worker():
            if worker.poll() is None:
                adb(args.worker,'shell','run-as',WORKER,'touch','cache/sdk-qualification-stop')
                worker.wait(timeout=130)
        stack.callback(stop_worker)
        wait_for_file(args.worker,WORKER,'sdk-qualification-peer.json',worker,50)
        grant = json.loads(adb(args.worker,'shell','run-as',WORKER,'cat','cache/sdk-qualification-peer.json',check=True).stdout)
        grant['port'] = int(port)
        adb(args.consumer,'shell',f"run-as {SAMPLE} sh -c 'umask 077; cat >cache/qa-worker.json'", input=json.dumps(grant),check=True)
        consumer = instrument(args.consumer,SAMPLE,'com.meshlit.sample.ConsumerTest')
        try:
            wait_for_file(args.consumer,SAMPLE,'ready-to-interrupt',consumer,60)
            stop_worker()
            adb(args.consumer,'shell','run-as',SAMPLE,'touch','cache/interrupted',check=True)
            consumer_log = consumer.communicate(timeout=35)[0]
            worker_log = worker.communicate(timeout=5)[0]
        finally:
            if consumer.poll() is None:
                consumer.terminate(); consumer.wait(timeout=10)
        for log in (worker_log,consumer_log):
            if 'OK (1 test)' not in log:
                raise RuntimeError(log[-2000:])
        def model(serial):
            return adb(serial,'shell','getprop','ro.product.model',check=True).stdout.strip()
        result = json.loads(adb(args.consumer,'shell','run-as',SAMPLE,'cat','cache/sdk-qualified-result.json',check=True).stdout)
        # Device identifiers and the session grant remain local to the test.
        result.pop('workerNode',None)
        report = dict(result=result,consumer=model(args.consumer), worker=model(args.worker), transport='Pinned TLS over private ADB forwarding',
                      consumerPackage=SAMPLE, workerPackage=WORKER, workerTest=worker_log.strip(), consumerTest=consumer_log.strip(),
                      outcomes=['COMPLETED', 'CANCELLED before RUN', 'REJECTED by provider budget', 'UNCERTAIN after connection loss'],
                      expectedValues=[0,6,12])
        args.output.write_text(json.dumps(report,indent=2)+'\n')


if __name__ == '__main__':
    main()
