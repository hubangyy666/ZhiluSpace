"""Inspect main-thread Compose work; inclusive durations are never added across stages."""
import argparse
import bisect
import hashlib
import json
from pathlib import Path

from perfetto.trace_processor import TraceProcessor
from frame_timing_from_trace import percentile

SQL = """SELECT s.id,s.parent_id,s.name,s.ts,s.dur FROM slice s
JOIN thread_track tt ON s.track_id=tt.id JOIN thread t USING(utid)
JOIN process p USING(upid) WHERE p.name='com.zhilu.space.benchmark'
AND t.is_main_thread=1 AND s.dur>0 ORDER BY s.ts"""


def stats(values):
    return {'count': len(values), 'total_ms': sum(values),
            **{f'P{p}_ms': percentile(values, p) for p in [50, 95, 99]},
            'max_ms': max(values)} if values else {'count': 0}


def union_ms(events):
    # Same-named nested trace sections must not double count time.
    end = 0
    total = 0
    for e in sorted(events, key=lambda e: e['ts']):
        total += max(0, e['ts'] + e['dur'] - max(end, e['ts']))
        end = max(end, e['ts'] + e['dur'])
    return total / 1e6


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('run', type=Path)
    args = p.parse_args()
    meta = json.loads((args.run / 'metadata.json').read_text(encoding='utf-8'))
    frames = json.loads((args.run / 'raw/frame-results.json').read_text(encoding='utf-8'))
    result = {'sql': SQL, 'script_sha256': hashlib.sha256(Path(__file__).read_bytes()).hexdigest(),
              'trace_sha256': meta['raw_sha256'], 'iterations': [], 'notes':
              'Stage spans include descendants; compare stages separately. Per-frame distributions use the same matched frames as frame timing.'}
    totals = {}
    frame_totals = {}
    for it in frames['iterations']:
        trace = args.run / 'raw' / it['trace']
        with TraceProcessor(trace=str(trace)) as tp:
            rows = [vars(r) for r in tp.query(SQL)]
        by_id = {r['id']: r for r in rows}
        selected = sorted([by_id[s['ui_slice']] for s in it['samples']], key=lambda e: e['ts'])
        starts = [e['ts'] for e in selected]
        grouped = {}
        per_frame = [{} for _ in selected]
        for r in rows:
            name = r['name']
            if not (name in ['AndroidOwner:measureAndLayout', 'Compose:recompose', 'HomeCard.measure',
                             'HomeCard.place', 'TextLayout', 'TextLayout:initLayout', 'Constructing StaticLayout'] or
                    any(x in name for x in ['VideoCard (', 'CourseCover (', 'LearningHero (',
                                           'HomeScreen (', 'HomeCardContent (', 'LazyLayoutPrefetch', 'compose:lazy'])):
                continue
            for component in ['VideoCard', 'CourseCover', 'LearningHero', 'HomeScreen', 'HomeCardContent']:
                if f'{component} (' in name:
                    name = component + '.compose'
                    break
            grouped.setdefault(name, []).append(r['dur'] / 1e6)
            n = bisect.bisect_right(starts, r['ts']) - 1
            if n >= 0 and r['ts'] + r['dur'] <= selected[n]['ts'] + selected[n]['dur']:
                per_frame[n].setdefault(name, []).append(r)
        for name, values in grouped.items():
            totals.setdefault(name, []).extend(values)
            frame_totals.setdefault(name, []).extend(union_ms(f.get(name, [])) for f in per_frame)
        top = {}
        for r in rows:
            n = r['name']
            a = top.setdefault(n, [0, 0, 0.0])
            a[0] += 1; a[1] += r['dur'] / 1e6; a[2] = max(a[2], r['dur'] / 1e6)
        result['iterations'].append({'trace': it['trace'], 'matched_frames': len(selected),
            'events': {n: stats(v) for n, v in grouped.items()},
            'per_frame': {n: stats([union_ms(f.get(n, [])) for f in per_frame]) for n in grouped},
            'top_main_slices': sorted([{'name': n, 'count': v[0], 'total_ms': v[1], 'max_ms': v[2]}
                                       for n, v in top.items()], key=lambda e: -e['total_ms'])[:90]})
    result['events'] = {n: stats(v) for n, v in totals.items()}
    result['per_frame'] = {n: stats(v) for n, v in frame_totals.items()}
    (args.run / 'compose-analysis.json').write_text(json.dumps(result, ensure_ascii=False, indent=2), encoding='utf-8')
    print(json.dumps(result['events'], ensure_ascii=False, indent=2))
    print('Per matched frame:', json.dumps(result['per_frame'], ensure_ascii=False, indent=2))


if __name__ == '__main__':
    main()
