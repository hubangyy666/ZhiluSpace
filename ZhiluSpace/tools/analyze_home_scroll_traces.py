"""Inspect image decode placement and trace quality in each measured iteration."""
import argparse
import json
from pathlib import Path

from perfetto.trace_processor import TraceProcessor

QUERIES = {
    "main_decode_events": """
      SELECT s.name,COUNT(*) n,SUM(s.dur)/1e6 total_ms,MAX(s.dur)/1e6 max_ms
      FROM slice s JOIN thread_track tt ON s.track_id=tt.id
      JOIN thread t USING(utid) JOIN process p USING(upid)
      WHERE p.name='com.zhilu.space.benchmark' AND t.is_main_thread=1
      AND s.dur>=0 AND lower(s.name) LIKE '%decod%' GROUP BY s.name ORDER BY max_ms DESC""",
    "all_decode_threads": """
      SELECT s.name,t.name thread,t.is_main_thread,COUNT(*) n,MAX(s.dur)/1e6 max_ms
      FROM slice s JOIN thread_track tt ON s.track_id=tt.id
      JOIN thread t USING(utid) JOIN process p USING(upid)
      WHERE p.name='com.zhilu.space.benchmark' AND s.dur>=0 AND lower(s.name) LIKE '%decod%'
      GROUP BY s.name,t.name,t.is_main_thread ORDER BY max_ms DESC LIMIT 60""",
    "main_long_frames": """
      SELECT s.id,s.ts,s.name,s.dur/1e6 ms FROM slice s
      JOIN thread_track tt ON s.track_id=tt.id JOIN thread t USING(utid) JOIN process p USING(upid)
      WHERE p.name='com.zhilu.space.benchmark' AND t.is_main_thread=1
      AND s.parent_id IS NULL AND s.name GLOB 'Choreographer#doFrame*'
      AND s.dur>16000000 ORDER BY s.dur DESC LIMIT 20""",
    "frame_classes": """
      SELECT a.jank_type,CASE WHEN a.dur<0 THEN 'unfinished' ELSE 'complete' END status,COUNT(*) n
      FROM actual_frame_timeline_slice a JOIN process p USING(upid)
      WHERE p.name='com.zhilu.space.benchmark' GROUP BY a.jank_type,status ORDER BY n DESC""",
    "trace_quality": "SELECT name,value,severity FROM stats WHERE value>0 AND severity IN ('error','data_loss')",
    "bounds": "SELECT start_ts,end_ts,(end_ts-start_ts)/1e9 span_s FROM trace_bounds",
}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("run", type=Path)
    args = parser.parse_args()
    results = {"queries": QUERIES, "iterations": {}}
    for f in sorted((args.run / "raw").glob("*.perfetto-trace")):
        with TraceProcessor(trace=str(f)) as tp:
            results["iterations"][f.name] = {k: [vars(r) for r in tp.query(sql)] for k, sql in QUERIES.items()}
        data = results["iterations"][f.name]
        print(f.name, "main decode:", json.dumps(data["main_decode_events"], ensure_ascii=False))
        print("quality:", json.dumps(data["trace_quality"], ensure_ascii=False))
    if not results["iterations"]:
        raise ValueError("No traces")
    (args.run / "trace-analysis.json").write_text(json.dumps(results, ensure_ascii=False, indent=2), encoding="utf-8")


if __name__ == "__main__":
    main()
