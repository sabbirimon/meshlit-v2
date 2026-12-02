#!/usr/bin/env python3
"""Repeat real CPU-vs-two-RPC-worker generation on one host. Not a phone/oversized proof."""
import argparse, hashlib, json, os, signal, socket, subprocess, time, urllib.request, uuid
import http.client
import importlib.util
import platform
import re
from pathlib import Path
from statistics import median
from threading import Event, Thread
from tempfile import NamedTemporaryFile


def placement_receipt(log, ports):
    placements = []
    for index, port_number in enumerate(ports):
        layers = re.findall(r'layer\s+(\d+) assigned to device RPC' + str(index) + r'\b', log)
        endpoint = re.escape(f'127.0.0.1:{port_number}')
        sizes = re.findall(r'\[' + endpoint + r'\] model buffer size =\s*([\d.]+) MiB', log)
        placements.append({'rpcIndex': index, 'assignedLayerIndices': sorted(set(map(int, layers))),
                           'reportedModelBufferMiB': max(map(float, sizes), default=0.0)})
    return placements


def stream_sample(number, token, options, route_start=None, on_first=None, timeout=30):
    payload = dict(options, stream=True, return_tokens=True)
    req = urllib.request.Request(
        f'http://127.0.0.1:{number}/completion',
        data=json.dumps(payload).encode(),
        headers={'Authorization': 'Bearer ' + token, 'Content-Type': 'application/json'},
    )
    started = time.perf_counter()
    ids, arrivals = [], []
    received = 0
    with urllib.request.urlopen(req, timeout=timeout) as response:
        while True:
            line = response.readline(65537)
            arrived = time.perf_counter()
            received += len(line)
            if not line or len(line) > 65536 or received > 1024 * 1024 or arrived - started > 120:
                raise ValueError('Missing completion or streaming response exceeded bounds')
            if not line.startswith(b'data:'):
                continue
            event = json.loads(line[5:])
            if event.get('stop') is True:
                if not ids or event.get('tokens_predicted') != len(ids):
                    raise ValueError('Stream count differs from the terminal generation count')
                break
            batch = event['tokens']
            if len(batch) != 1 or type(batch[0]) is not int or len(ids) >= options['n_predict']:
                raise ValueError('Expected one observed token ID per generation event')
            ids.extend(batch)
            arrivals.append(arrived)
            if on_first and len(ids) == 1:
                on_first()
    sample = {
        'output_tokens': len(ids),
        'first_token_ms': 1000 * (arrivals[0] - started),
        'request_ms': 1000 * (arrived - started),
        'inter_token_ms': [1000 * (b - a) for a, b in zip(arrivals, arrivals[1:])],
        'generation_timings': event['timings'],
    }
    if route_start is not None:
        sample['route_start_to_first_token_ms'] = 1000 * (arrivals[0] - route_start)
    return ids, sample


def profile_route(number, token, options, warm_runs, route_start, ready, processes, timeout=30):
    import psutil
    monitored = [psutil.Process(p.pid) for p in processes]
    peak = 0
    finished = Event()
    errors = []

    def sample_memory():
        nonlocal peak
        try:
            while True:
                peak = max(peak, sum(proc.memory_info().rss for proc in monitored))
                if finished.wait(.05):
                    return
        except psutil.Error as error:
            errors.append(error)

    monitor = Thread(target=sample_memory)
    monitor.start()
    try:
        ids, cold = stream_sample(number, token, options, route_start, timeout=timeout)
        warm = []
        start = time.perf_counter()
        for _ in range(warm_runs):
            repeated, measurement = stream_sample(number, token, options, timeout=timeout)
            if repeated != ids:
                raise ValueError('Token IDs changed between identical requests')
            warm.append(measurement)
        elapsed = time.perf_counter() - start
    finally:
        finished.set()
        monitor.join()
    if errors:
        raise RuntimeError('Unable to measure process RSS') from errors[0]
    return ids, {
        'route_start_to_ready_ms': 1000 * (ready - route_start),
        'first_request': cold,
        'warm_requests': warm,
        'warm_median_first_token_ms': median(row['first_token_ms'] for row in warm),
        'warm_tokens_per_second': sum(row['output_tokens'] for row in warm) / elapsed,
        'sampled_peak_sum_rss_bytes': peak,
        'rss_sample_interval_ms': 50,
        'token_ids_sha256': hashlib.sha256(json.dumps(ids, separators=(',', ':')).encode()).hexdigest(),
    }


def port():
    with socket.socket() as sock:sock.bind(('127.0.0.1',0));return sock.getsockname()[1]
def main():
    parser=argparse.ArgumentParser(description=__doc__);parser.add_argument('--model',type=Path,required=True);parser.add_argument('--sha256',required=True);parser.add_argument('--output',type=Path,required=True)
    parser.add_argument('--binary-dir',type=Path,help='Existing reviewed host build; no download or rebuild')
    parser.add_argument('--reference-kernels',action='store_true',help='Disable repacking and flash attention on both paths for a controlled CPU comparison')
    parser.add_argument('--profile-runs',type=int,default=0,help='Warm streaming requests after first request for each route (0 disables profiling; requires psutil)')
    parser.add_argument('--tokens',type=int,default=32,help='Maximum generated tokens per request (1–128)')
    parser.add_argument('--first-worker-port', type=int, help='Forwarded first phone worker in a two-phone run')
    parser.add_argument('--second-worker-port', type=int, help='Already approved worker forwarded to loopback. RSS only covers local processes.')
    parser.add_argument('--test-worker-loss', action='store_true', help='Signal the test harness after the first token of a final request')
    parser.add_argument('--request-timeout', type=int, choices=range(10, 301), metavar='10..300', default=30)
    args=parser.parse_args()
    if args.first_worker_port is not None and (not args.second_worker_port or args.first_worker_port == args.second_worker_port or not 1024 <= args.first_worker_port <= 65535):
        parser.error('Two-phone placement needs two distinct valid forwarded ports')
    if args.second_worker_port and not args.profile_runs:
        parser.error('Forwarded profiling requires at least one warm request')
    if args.test_worker_loss and not args.second_worker_port:
        parser.error('Worker loss testing needs an explicitly forwarded test worker')
    if args.second_worker_port is not None and not 1024 <= args.second_worker_port <= 65535:
        parser.error('Invalid forwarded worker port')
    if not 0 <= args.profile_runs <= 30 or not 1 <= args.tokens <= 128:
        parser.error('profile-runs must be 0–30 and tokens must be 1–128')
    if args.profile_runs and importlib.util.find_spec('psutil') is None:
        parser.error('Profiling requires psutil in the Python environment running this script')
    root=Path(__file__).resolve().parents[1];binary=(args.binary_dir or root/'build/pipeline-host/bin').resolve();model=args.model.resolve()
    def sha256(path):
        digest=hashlib.sha256()
        with path.open('rb') as stream:
            for chunk in iter(lambda:stream.read(1024*1024),b''):digest.update(chunk)
        return digest.hexdigest()
    for name in ('llama-server','ggml-rpc-server'):
        if not (binary/name).is_file():raise ValueError('Missing installed native binary: '+name)
    digest=sha256(model)
    if digest!=args.sha256:raise ValueError('Model digest mismatch')
    args.output.mkdir(parents=True,exist_ok=True);processes=[];logs=[];token=uuid.uuid4().hex+uuid.uuid4().hex
    with NamedTemporaryFile('w',dir=args.output,prefix='temporary-api-key-',delete=False) as handle:
        handle.write(token)
        key=Path(handle.name)
    def launch(name,argv):
        stream=(args.output/(name+'.log')).open('w');logs.append(stream)
        proc=subprocess.Popen(argv,stdout=stream,stderr=subprocess.STDOUT,stdin=subprocess.DEVNULL,start_new_session=True);processes.append(proc);return proc
    def request(number,path,data=None):
        req=urllib.request.Request('http://127.0.0.1:'+str(number)+path,data=None if data is None else json.dumps(data).encode(),headers={'Authorization':'Bearer '+token,'Content-Type':'application/json'})
        with urllib.request.urlopen(req,timeout=args.request_timeout if data is not None else 5) as response:
            raw=response.read(1024*1024+1)
            if len(raw)>1024*1024:raise ValueError('Response budget exceeded')
            return json.loads(raw)
    def server(name,rpc=None):
        number=port();argv=[str(binary/'llama-server'),'-m',str(model),'--host','127.0.0.1','--port',str(number),'--api-key-file',str(key),'--no-ui','-v','-t','2','-c','256','--parallel','1']
        if args.reference_kernels:argv+=['--no-repack','--flash-attn','off']
        argv+=['--device','none','-ngl','0'] if rpc is None else ['--rpc',rpc,'--device','RPC0,RPC1','-ngl','99','--split-mode','layer','--tensor-split','1,1']
        proc=launch(name,argv);deadline=time.monotonic()+90
        while time.monotonic()<deadline:
            if proc.poll() is not None:raise ValueError('Native server stopped; inspect log')
            try:
                if request(number,'/health').get('status')=='ok':return number,proc
            except Exception:pass
            time.sleep(.2)
        raise TimeoutError('Native server readiness deadline')
    def stop(proc):
        if proc.poll() is None:
            os.killpg(proc.pid,signal.SIGTERM)
            try:proc.wait(timeout=5)
            except subprocess.TimeoutExpired:os.killpg(proc.pid,signal.SIGKILL);proc.wait()
    try:
        options={'prompt':'Once upon a time','seed':42,'temperature':0,'n_predict':args.tokens,'stream':False,'cache_prompt':False}
        profiles = {}
        profile_ids = {}
        def measure(name, number, route_start, procs):
            ready = time.perf_counter()
            if args.profile_runs:
                profile_ids[name], profiles[name] = profile_route(number, token, options, args.profile_runs,
                    route_start, ready, procs, args.request_timeout)
            verification = dict(options, return_tokens=True) if args.profile_runs else options
            if args.second_worker_port:
                verification = dict(verification, n_probs=3)
            reply = request(number,'/completion',verification)
            if args.profile_runs and reply['tokens'] != profile_ids[name]:
                raise ValueError('Streamed token IDs differ from non-streaming reference')
            return reply
        start = time.perf_counter()
        number,proc=server('baseline')
        baseline=measure('baseline',number,start,[proc])
        stop(proc)
        start = time.perf_counter()
        worker_processes = []
        workers=[args.first_worker_port or port(), args.second_worker_port or port()]
        local_count = 2 - sum(p is not None for p in (args.first_worker_port,args.second_worker_port))
        for i,p in enumerate(workers[:local_count]):
            worker=launch('worker'+str(i),[str(binary/'ggml-rpc-server'),'-H','127.0.0.1','-p',str(p),'-t','2','-d','CPU'])
            worker_processes.append(worker)
            deadline=time.monotonic()+30
            while worker.poll() is None:
                try:
                    with socket.create_connection(('127.0.0.1',p),timeout=1): break
                except OSError:
                    if time.monotonic()>=deadline: raise TimeoutError('Native worker readiness deadline')
                    time.sleep(.1)
            else: raise RuntimeError('Native worker exited before readiness')
        number,proc=server('distributed',','.join('127.0.0.1:'+str(p) for p in workers))
        distributed=measure('two_workers',number,start,[proc,*worker_processes])
        logs[-1].flush();text=(args.output/'distributed.log').read_text()
        identical = baseline['content'] == distributed['content']
        placements = placement_receipt(text, workers)
        placement = all(p['assignedLayerIndices'] and p['reportedModelBufferMiB'] > 0 for p in placements)
        for name,value in [('baseline-response',baseline),('distributed-response',distributed)]:(args.output/(name+'.json')).write_text(json.dumps(value,indent=2))
        def measurements(response):
            return {'prompt_tokens':response.get('tokens_evaluated'), 'output_tokens':response.get('tokens_predicted'),
                'timings':response.get('timings'), 'peak_memory_bytes':None, 'first_token_ms':None,
                'inter_token_ms':None}
        result={'model_sha256':digest,'model_bytes':model.stat().st_size,'identical_output':identical,'two_remote_buffers':placement,'physical_phone_proof':False,'oversized_model_proof':False,'tls_transport_proof':False,'runtime':'existing pinned native CPU host binaries',
            'binary_sha256':{name:sha256(binary/name) for name in ('llama-server','ggml-rpc-server')},
            'baseline':measurements(baseline),'two_workers':measurements(distributed),
            'reference_kernels':args.reference_kernels,'worker_placement':placements,
            'measurement_scope':'Non-streaming CPU generation on one host; memory and streaming latency unmeasured'}
        if args.profile_runs:
            same_ids = profile_ids['baseline'] == profile_ids['two_workers']
            result['identical_token_ids'] = same_ids
            if not same_ids:
                result['token_ids'] = profile_ids
                if args.second_worker_port:
                    for index, (local_id, mixed_id) in enumerate(zip(profile_ids['baseline'], profile_ids['two_workers'])):
                        if local_id != mixed_id:
                            result['first_disagreement'] = {'output_token_number': index + 1}
                            for name, reply in (('baseline', baseline), ('two_workers', distributed)):
                                candidates = reply['completion_probabilities'][index]['top_logprobs']
                                result['first_disagreement'][name] = [
                                    {'id': candidate['id'], 'logprob': candidate['logprob']} for candidate in candidates]
                            break
            result['streaming'] = profiles
            host = {'system': platform.system(), 'kernel_release': platform.release(),
                    'architecture': platform.machine(), 'logical_cpus': os.cpu_count()}
            if host['system'] == 'Darwin':
                host['os_version'] = subprocess.check_output(
                    ['sw_vers', '-productVersion'], text=True,
                    env={**os.environ, 'SYSTEM_VERSION_COMPAT': '0'}).strip()
                host['cpu'] = subprocess.check_output(['sysctl', '-n', 'machdep.cpu.brand_string'], text=True).strip()
            result['host'] = host
            result['generation_options'] = options
            result['requested_tokens'] = args.tokens
            result['warm_requests_per_route'] = args.profile_runs
            result['measurement_scope'] = ('One host, local route then two loopback workers, two threads per native process. '
                'Startup includes worker readiness for split placement. Model file cache can be warm. '
                'Token arrival uses the client clock. Sampled summed RSS covers requests and may count shared pages twice.')
            for name, data in profiles.items():
                result[name]['first_token_ms'] = data['first_request']['first_token_ms']
                result[name]['inter_token_ms'] = data['first_request']['inter_token_ms']
        if args.second_worker_port:
            result['forwarded_second_worker'] = True
            result['forwarded_first_worker'] = args.first_worker_port is not None
            result['measurement_scope'] = result['measurement_scope'].replace('One host, local route then two loopback workers',
                'Local route then two externally forwarded workers' if args.first_worker_port else 'Local route then a local worker and an externally forwarded second worker')
            result['measurement_scope'] += ' Summed RSS excludes the forwarded worker. Physical identity requires the transport receipt.'
        if args.test_worker_loss:
            marker = args.output / 'interrupt-test-worker'
            if marker.exists():
                raise ValueError('Worker loss proof needs a fresh output directory')
            try:
                stream_sample(number, token, dict(options, n_predict=128), timeout=args.request_timeout,
                              on_first=lambda: marker.touch(exist_ok=False))
            except (OSError, ValueError, http.client.HTTPException) as err:
                if not marker.is_file():
                    raise
                result['worker_loss'] = {'first_token_seen': True, 'completed': False, 'error': type(err).__name__}
            else:
                raise ValueError('Interrupted generation unexpectedly completed')
        (args.output/'proof.json').write_text(json.dumps(result,indent=2));print(json.dumps(result))
        if not identical or not placement or result.get('identical_token_ids') is False:
            raise ValueError('Native output/placement check failed; see proof.json')
    finally:
        for proc in reversed(processes):stop(proc)
        for stream in logs:stream.close()
        key.unlink(missing_ok=True)
if __name__ == '__main__':
    def terminate(signum, frame):
        raise SystemExit(128 + signum)

    signal.signal(signal.SIGTERM, terminate)
    main()
