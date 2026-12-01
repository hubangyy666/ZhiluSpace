"""Recompute frame metrics from raw Perfetto slices using AndroidX 1.3.3 definitions.

Reference: AndroidX benchmark-macro/perfetto/FrameTimingQuery.kt (AOSP, Apache-2.0).
CPU stage = RenderThread DrawFrame end - main doFrame start (elapsed, not CPU sum).
Overrun = max(actual end, DrawFrame end) - expected end.
Actual slices are matched by overlap, once each, to handle Android frame token drift.
This is our offline analyzer, not a successful AndroidX Macrobenchmark execution.
"""
import argparse
import hashlib
import json
import math
import re
from pathlib import Path

from perfetto.trace_processor import TraceProcessor

SQL = '''
SELECT CASE WHEN s.name GLOB 'Choreographer#doFrame*' THEN 'ui' ELSE 'rt' END kind,
 s.id,s.name,s.ts,s.dur FROM slice s
 JOIN thread_track tt ON s.track_id=tt.id JOIN thread t USING(utid) JOIN process p USING(upid)
 WHERE p.name='com.zhilu.space.benchmark' AND s.dur>0 AND (
 (t.is_main_thread=1 AND s.parent_id IS NULL AND s.name GLOB 'Choreographer#doFrame*' AND s.name NOT LIKE '%resynced%')
 OR (t.name='RenderThread' AND s.name GLOB 'DrawFrame*'))
UNION ALL
SELECT 'actual',a.id,a.name,a.ts,a.dur FROM actual_frame_timeline_slice a JOIN process p USING(upid)
 WHERE p.name='com.zhilu.space.benchmark' AND a.dur>0
UNION ALL
SELECT 'expected',a.id,a.name,a.ts,a.dur FROM expected_frame_timeline_slice a JOIN process p USING(upid)
 WHERE p.name='com.zhilu.space.benchmark' AND a.dur>0
ORDER BY ts
'''


def sha(p): return hashlib.sha256(p.read_bytes()).hexdigest()


def percentile(values, p):
    s = sorted(values); i = (len(s) - 1) * p / 100; j = int(i)
    return s[j] * (1 - (i - j)) + s[min(j + 1, len(s) - 1)] * (i - j)


def search(slices, frame_id):
    low, high = 0, len(slices) - 1
    while low <= high:
        mid = (low + high) // 2
        if slices[mid]['frame_id'] < frame_id: low = mid + 1
        elif slices[mid]['frame_id'] > frame_id: high = mid - 1
        else: return slices[mid]
    return None


def extract(trace):
    with TraceProcessor(trace=str(trace)) as tp:
        rows = [vars(r) for r in tp.query(SQL)]
        quality = [vars(r) for r in tp.query("SELECT name,value,severity FROM stats WHERE value>0 AND severity IN ('error','data_loss')")]
    groups = {k: [] for k in ['ui', 'rt', 'actual', 'expected']}
    for r in rows:
        match = re.search(r'(-?\d+)$', r['name'])
        if not match: raise ValueError(f"Frame without token: {r}")
        r['frame_id'] = int(match.group(1)); r['end'] = r['ts'] + r['dur']
        groups[r['kind']].append(r)
    if any(not groups[k] for k in groups): raise ValueError(f"Missing frame data: {[ (k,len(v)) for k,v in groups.items() ]}")
    for k in ['ui', 'expected']:
        if any(a['frame_id'] > b['frame_id'] for a, b in zip(groups[k], groups[k][1:])):
            raise ValueError(f"Frame tokens out of order in {k}; inspect trace")
    actual_pool = list(groups['actual']); samples = []; rt_ui_pairs = 0
    for rt in groups['rt']:
        ui = search(groups['ui'], rt['frame_id'])
        if ui is None: continue
        rt_ui_pairs += 1
        mid = ui['ts'] + ui['dur'] // 2
        actual = next((a for a in reversed(actual_pool) if a['ts'] < ui['ts'] + 50_000 and a['ts'] <= mid <= a['end']), None)
        if actual is None: continue
        actual_pool.remove(actual)
        expected = search(groups['expected'], actual['frame_id'])
        if expected is None: continue
        cpu = (rt['end'] - ui['ts']) / 1e6
        if cpu <= 0: raise ValueError("Invalid matched CPU span")
        samples.append({'ui_slice': ui['id'], 'rt_slice': rt['id'], 'actual_slice': actual['id'],
                        'expected_slice': expected['id'], 'ui_ts': ui['ts'], 'frame_id': rt['frame_id'],
                        'frameDurationCpuMs': cpu, 'frameOverrunMs': (max(actual['end'], rt['end']) - expected['end']) / 1e6})
    if len(samples) < 100: raise ValueError(f"Too few matched frames: {len(samples)}")
    return {'samples': samples, 'source_counts': {k: len(v) for k, v in groups.items()},
            'rt_ui_pairs': rt_ui_pairs, 'matched_frames': len(samples), 'trace_quality': quality}


def main():
    p = argparse.ArgumentParser(description=__doc__); p.add_argument('run', type=Path); args = p.parse_args()
    meta = json.loads((args.run/'metadata.json').read_text(encoding='utf-8'))
    if meta['status'] != 'complete' or meta['protocol'] != 2: raise ValueError('Not a complete native recording')
    traces = sorted((args.run/'raw').glob('*.perfetto-trace'))
    if len(traces) != meta['iterations']: raise ValueError('Missing traces')
    iterations = []
    for trace in traces:
        if sha(trace) != meta['raw_sha256'][trace.name]: raise ValueError('Trace changed')
        result = extract(trace); result['trace'] = trace.name; iterations.append(result)
        print(trace.name, 'frames', result['matched_frames'], 'quality', result['trace_quality'], flush=True)
    sampled = {}
    for name in ['frameDurationCpuMs','frameOverrunMs']:
        runs = [[f[name] for f in it['samples']] for it in iterations]
        values = [v for run in runs for v in run]
        sampled[name] = {'runs': runs, **{f'P{p}': percentile(values,p) for p in [50,90,95,99]}}
    output = {'producer': 'zhilu-offline-perfetto-v2', 'analyzer_sha256': sha(Path(__file__)),
              'trace_sha256': meta['raw_sha256'], 'sql': SQL, 'iterations': iterations,
              'benchmarks': [{'className':'HomeScrollTrace','name':'fixed_adb_scroll',
                              'repeatIterations': meta['iterations'], 'sampledMetrics':sampled}]}
    result_path = args.run/'raw/frame-results.json'
    result_path.write_text(json.dumps(output,ensure_ascii=False,indent=2),encoding='utf-8')
    (args.run/'analysis-metadata.json').write_text(json.dumps({'analyzer_sha256':output['analyzer_sha256'],
        'result_sha256':sha(result_path)},indent=2),encoding='utf-8')
    for name, item in sampled.items(): print(name,{k:v for k,v in item.items() if k!='runs'})


if __name__ == '__main__': main()
