"""Validate native Perfetto-derived frames and compare two complete, matching runs."""
import argparse
import csv
import json
import math
import hashlib
import re
from pathlib import Path


def percentile(values, p):
    data = sorted(values)
    index = (len(data) - 1) * p / 100
    lo = int(index)
    hi = min(lo + 1, len(data) - 1)
    return data[lo] * (1 - (index - lo)) + data[hi] * (index - lo)


def load(directory):
    meta = json.loads((directory / "metadata.json").read_text(encoding="utf-8"))
    if meta["status"] != "complete" or meta["iterations"] < 3:
        raise ValueError("Incomplete or smoke run cannot become final measurement")
    for name, expected in meta["raw_sha256"].items():
        if hashlib.sha256((directory / "raw" / name).read_bytes()).hexdigest() != expected:
            raise ValueError(f"Raw file changed: {name}")
    files = list((directory / "raw").glob("frame-results.json"))
    if len(files) != 1:
        raise ValueError("Expected one native frame result JSON")
    data = json.loads(files[0].read_text(encoding="utf-8"))
    analysis = json.loads((directory / "analysis-metadata.json").read_text(encoding="utf-8"))
    if data['producer'] != 'zhilu-offline-perfetto-v2' or hashlib.sha256(files[0].read_bytes()).hexdigest() != analysis['result_sha256']:
        raise ValueError('Derived frame result changed or wrong producer')
    if data['trace_sha256'] != meta['raw_sha256']:
        raise ValueError('Derived result trace hashes differ')
    if len(data["benchmarks"]) != 1:
        raise ValueError("Expected only the home scroll benchmark")
    bench = data["benchmarks"][0]
    if bench["repeatIterations"] != meta["iterations"]:
        raise ValueError("Iteration count mismatch")
    if bench["className"] != "HomeScrollTrace":
        raise ValueError("Wrong test class")
    metrics = bench["sampledMetrics"]
    for name in ["frameDurationCpuMs", "frameOverrunMs"]:
        item = metrics[name]
        if len(item["runs"]) != meta["iterations"] or any(len(r) < 100 for r in item["runs"]):
            raise ValueError("Missing iteration or too few frames")
        values = [x for run in item["runs"] for x in run]
        if not all(isinstance(x, (float, int)) and math.isfinite(x) for x in values):
            raise ValueError("Invalid frame values")
        if name == "frameDurationCpuMs" and min(values) <= 0:
            raise ValueError("Non-positive CPU frame duration")
        for p in [50, 90, 95, 99]:
            if not math.isclose(percentile(values, p), item[f"P{p}"], abs_tol=1e-7):
                raise ValueError("Stored percentile does not match raw frames")
    traces = list((directory / "raw").glob("*.perfetto-trace"))
    if len(traces) != meta["iterations"] or any(p.stat().st_size < 10_000 for p in traces):
        raise ValueError("Trace missing or truncated")
    return meta, data


def compare(before, after, destination, pairing_audit=None):
    bm, bd = load(before)
    am, ad = load(after)
    if (bm["variant"], am["variant"]) != ("baseline", "optimized"):
        raise ValueError("Expected baseline then optimized")
    experiment = bm['artifacts'].get('experiment', 'images')
    if experiment != am['artifacts'].get('experiment', 'images'):
        raise ValueError('Different optimization experiments')
    for key in ["protocol", "controller_sha256", "config_sha256", "gesture_sha256", "bounds", "serial", "model", "fingerprint", "sdk", "environment", "iterations", "compilation", "journey"]:
        if bm[key] != am[key]:
            raise ValueError(f"Different comparison condition: {key}")
    if bd['analyzer_sha256'] != ad['analyzer_sha256']: raise ValueError('Different offline analyzers')
    for m in [bm, am]:
        for package, file in [("com.zhilu.space.benchmark", "app-benchmark.apk")]:
            if m["installed_sha256"][package] != m["artifacts"]["apk_sha256"][file]:
                raise ValueError("Installed artifact does not match frozen APK")
    bs, aas = (m["artifacts"]["source_sha256"] for m in [bm, am])
    # Archived failed Macrobenchmark scaffolding did not execute in this native protocol.
    bs, aas = ({k:v for k,v in s.items() if k.startswith('app/') or k=='gradle/libs.versions.toml'} for s in [bs,aas])
    changed = sorted(k for k in bs.keys() | aas.keys() if bs.get(k) != aas.get(k))
    allowed = {"app/build.gradle.kts", "gradle/libs.versions.toml",
               "app/src/main/java/com/zhilu/space/ZhiluApp.kt",
               "app/src/main/java/com/zhilu/space/ui/home/HomeScreen.kt",
               "app/src/main/java/com/zhilu/space/ui/components/LearningComponents.kt",
               "app/src/main/java/com/zhilu/space/ui/upload/UploadScreen.kt",
               "app/src/main/java/com/zhilu/space/ui/study/StudyScreen.kt"}
    if experiment == 'compose-layout':
        allowed = {'app/src/main/java/com/zhilu/space/ui/home/' + name for name in
                   ['HomeScreen.kt', 'HomeCourseItem.kt', 'CourseCardLayout.kt']}
    if set(changed) - allowed:
        raise ValueError(f"Unrelated sources changed: {set(changed) - allowed}")
    destination.mkdir(parents=True, exist_ok=False)
    rows, samples = [], []
    for metric in ["frameDurationCpuMs", "frameOverrunMs"]:
        items = [d["benchmarks"][0]["sampledMetrics"][metric] for d in [bd, ad]]
        for variant, item in zip(["baseline", "optimized"], items):
            for iteration, run in enumerate(item["runs"], 1):
                for frame, value in enumerate(run, 1):
                    samples.append([variant, iteration, metric, frame, value])
        for p in [50, 90, 95, 99]:
            old, new = (x[f"P{p}"] for x in items)
            rows.append({"metric": metric, "percentile": p, "baseline_ms": old, "optimized_ms": new,
                         "delta_ms": new - old,
                         "reduction_percent": (old - new) / old * 100 if metric == "frameDurationCpuMs" else None})
    result = {"experiment": experiment, "environment": bm["environment"], "device": bm["model"], "iterations_per_variant": bm["iterations"],
              "before": str(before), "after": str(after), "changed_sources": changed, "comparisons": rows,
              "frame_count": {}, "per_iteration": {}, "percentile_method": "AndroidX 1.3.3 linear interpolation at p*(n-1)",
              "limitations": ["Native ADB gestures + Perfetto; offline metrics follow AndroidX definitions, not a successful Macrobenchmark run",
                              "Full AOT; fixed journey with local resources; warmup excluded; not startup/network FPS or power benchmark",
                              "No CPU frequency lock; inspect retained thermal/display snapshots and trace quality before resume use",
                              "frameDurationCpuMs spans main-frame start through RenderThread end, not aggregate active CPU execution time"]}
    for variant, data in [("baseline", bd), ("optimized", ad)]:
        m = data["benchmarks"][0]["sampledMetrics"]
        result["frame_count"][variant] = [len(r) for r in m["frameDurationCpuMs"]["runs"]]
        result["per_iteration"][variant] = {
            name: [{"frames": len(r), "P95": percentile(r, 95), "P99": percentile(r, 99)} for r in val["runs"]]
            for name, val in m.items()}
    result['trace_diagnostics'] = {}
    for variant, directory, data in [('baseline',before,bd),('optimized',after,ad)]:
        trace_data = json.loads((directory/'trace-analysis.json').read_text(encoding='utf-8'))
        decode_count = sum(row['n'] for it in trace_data['iterations'].values()
                           for row in it['main_decode_events']
                           if row['name'].startswith('Decoding ') and row['name'].endswith(' bitmap'))
        frames = sum(it['matched_frames'] for it in data['iterations'])
        candidates = sum(it['rt_ui_pairs'] for it in data['iterations'])
        conditions = {}
        for stage in ['before','after']:
            battery = (directory/f'{stage}-battery.txt').read_text(encoding='utf-8')
            thermal = (directory/f'{stage}-thermalservice.txt').read_text(encoding='utf-8')
            display = (directory/f'{stage}-display.txt').read_text(encoding='utf-8')
            conditions[stage] = {
                'charging': any(re.search(r'^\s*'+kind+r' powered:\s*true',battery,re.M) for kind in ['AC','USB','Wireless','Dock']),
                'battery_percent':int(re.search(r'^\s*level:\s*(\d+)',battery,re.M).group(1)),
                'battery_temperature_c':int(re.search(r'^\s*temperature:\s*(\d+)',battery,re.M).group(1))/10,
                'thermal_status':int(re.search(r'Thermal Status:\s*(\d+)',thermal).group(1)),
                'display_render_fps_snapshot':float(re.search(r'renderFrameRate ([0-9.]+)',display).group(1))}
        result['trace_diagnostics'][variant] = {'main_bitmap_decode_events':decode_count,
            'rt_ui_pairs':candidates,'fully_matched_frames':frames,'pair_coverage_percent':frames/candidates*100,
            'conditions':conditions,'quality_by_iteration':{it['trace']:it['trace_quality'] for it in data['iterations']}}
    old_conditions, new_conditions = [result['trace_diagnostics'][v]['conditions'] for v in ['baseline','optimized']]
    result['timing_conditions_changed'] = (old_conditions['before']['charging'] != new_conditions['before']['charging'] or
        abs(old_conditions['before']['battery_temperature_c'] - new_conditions['before']['battery_temperature_c']) > 3)
    if result['timing_conditions_changed']:
        result['limitations'].append('Charging state or temperature differed materially; timings are observations, not an isolated causal gain. Prefer repeatable trace event counts in resume.')
    if pairing_audit:
        audit=json.loads(pairing_audit.read_text(encoding='utf-8'))
        for variant,data in [('baseline',bd),('optimized',ad)]:
            if audit['trace_sha256'][variant] != data['trace_sha256']:
                raise ValueError('Pairing audit belongs to different traces')
        result['pairing_audit']=audit
    (destination / "comparison.json").write_text(json.dumps(result, ensure_ascii=False, indent=2), encoding="utf-8")
    with (destination / "comparison.csv").open("w", encoding="utf-8-sig", newline="") as f:
        writer = csv.DictWriter(f, rows[0].keys()); writer.writeheader(); writer.writerows(rows)
    with (destination / "frame-samples.csv").open("w", encoding="utf-8-sig", newline="") as f:
        writer = csv.writer(f); writer.writerow(["variant", "iteration", "metric", "sample_index", "ms"]); writer.writerows(samples)
    lines = ["知录空间：首页固定滑动对照", f"设备：{bm['model']} / API {bm['sdk']} / {bm['environment']}",
             f"每版 {bm['iterations']} 轮；Full AOT；每轮预热后执行三趟上下滑动。", str(result["frame_count"]),
             "原始 Perfetto 帧按 AndroidX 1.3.3 定义离线配对；不是 Macrobenchmark 成功运行报告。",
             "分位数使用线性插值，合并原始帧，未平均各轮 P95。", ""]
    for r in rows:
        lines.append(f"{r['metric']} P{r['percentile']}: {r['baseline_ms']:.3f} -> {r['optimized_ms']:.3f} ms"
                     + (f"，下降 {r['reduction_percent']:.1f}%" if r['reduction_percent'] is not None else f"，差值 {r['delta_ms']:.3f} ms"))
    lines += ["", "各轮 P95/P99 与源文件差异见 comparison.json；逐帧数据见 frame-samples.csv。",
              "这是固定操作的受控真机对照，不代表任意操作、任意手机或真实用户流量。",
              "需结合 trace 的解码线程、丢失统计及系统热状态解释，不能只看一个百分比。"]
    lines += ['', '主线程位图解码事件（预热后的测量窗，按 Decoding ... bitmap 单层事件计数）：']
    for variant in ['baseline','optimized']:
        info=result['trace_diagnostics'][variant]
        lines += [f"{variant}: {info['main_bitmap_decode_events']} 次；完整帧配对 {info['fully_matched_frames']}/{info['rt_ui_pairs']}（{info['pair_coverage_percent']:.2f}%）",
                  str(info['conditions'])]
    quality=[q for info in result['trace_diagnostics'].values() for qs in info['quality_by_iteration'].values() for q in qs]
    lines += ['', '解析告警名称：'+str(sorted({q['name'] for q in quality})),
              'data_loss 类告警计数（如 buffer/packet）：'+str(sum(q['value'] for q in quality if q['severity']=='data_loss')),
              '另有负时间戳事件被解析器丢弃：'+str(sum(q['value'] for q in quality if q['name']=='trace_sorter_negative_timestamp_dropped')),
              '主指标只使用可复核的完整 UI/RenderThread/FrameTimeline 配对帧，不据此报告全段 FPS 或全局卡顿率。']
    if pairing_audit:
        old,new=(audit[v]['all_pairs_P99'] for v in ['baseline','optimized'])
        lines += [f'额外复核全部 UI/RenderThread 周期：P99 {old:.3f} -> {new:.3f} ms，下降 {(old-new)/old*100:.1f}%；详见 pairing-audit.json。']
    for p in ['P95','P99']:
        old,new=(result['per_iteration'][v]['frameDurationCpuMs'] for v in ['baseline','optimized'])
        lines += [p+' 各轮（原版 -> 新版）：'+', '.join(f'{a[p]:.3f} -> {b[p]:.3f}' for a,b in zip(old,new))+' ms。']
    primary=next(r for r in rows if r['metric']=='frameDurationCpuMs' and r['percentile']==99)
    lines += ['保留全部轮次，不声称任意操作都改善固定比例。',
              '本轮没有测量冷启动、网络 RTT、功耗或图片内存用量降幅；缓存上限不是实际占用的测量值。',
              '', '推荐简历表述：',
              f"使用 Android Studio Profiler / System Trace 定位首页主线程同步图片解码，通过 Coil 实现按显示尺寸异步加载与共享内存缓存；在 {bm['model']} 固定滑动的 {bm['iterations']} 轮预热对照中，绘制帧 CPU 阶段 P99 从 {primary['baseline_ms']:.1f}ms 变为 {primary['optimized_ms']:.1f}ms，耗时变化为 {-primary['reduction_percent']:.1f}%。"]
    if experiment == 'compose-layout':
        resume_index = len(lines) - 1
        lines[-1] = (f"通过 System Trace 定位首页滚动中的组合和测量开销，按 contentType 复用异构列表项，"
                     f"将分页展示转换移出组合路径；在 {bm['model']} 固定滑动的 {bm['iterations']} 轮预热对照中，"
                     f"绘制帧 CPU 阶段 P99 从 {primary['baseline_ms']:.2f}ms 变为 {primary['optimized_ms']:.2f}ms。")
        components = {}
        for variant, directory in [('baseline', before), ('optimized', after)]:
            c = json.loads((directory / 'compose-analysis.json').read_text(encoding='utf-8'))
            if c['trace_sha256'] != (bd if variant == 'baseline' else ad)['trace_sha256']:
                raise ValueError('Compose analysis belongs to different traces')
            components[variant] = c
        if components['baseline']['script_sha256'] != components['optimized']['script_sha256']:
            raise ValueError('Different Compose analyzers')
        a, b = [components[v]['events']['HomeCard.measure'] for v in ['baseline', 'optimized']]
        ta, tb = [components[v]['events']['TextLayout:initLayout']['count'] for v in ['baseline', 'optimized']]
        lines[resume_index] = (f"使用 Profiler / System Trace 定位首页滚动中的组合与测量开销，通过 contentType 复用异构列表项、"
                               f"后台转换并缓存分页展示模型；在 {bm['model']} 三轮固定滑动预热测试中，测量窗内文字布局构建事件"
                               f"由 {ta} 次降至 {tb} 次，减少 {(ta-tb)/ta*100:.1f}%。")
        lines += ['整帧指标需结合各轮波动和线程等待解释；原版第一轮存在 RenderThread dequeueBuffer 等待尖峰，不以合并 P99 降幅作为简历收益。',
                  '函数级 SDK tracing 在该手机未成功握手；正式数据使用系统 Compose / lazy-prefetch 事件和相同的卡片 measure/place 手工 trace。']
        if result['timing_conditions_changed']:
            lines += ['两组充电状态或温度不同，卡片和整帧耗时只能作为观察数据，不把耗时降幅写成隔离变量后的优化收益；简历优先引用可重复的布局构建事件计数。']
        lines += ['', 'Compose 组件事件（含子调用；不同阶段不可相加；每次事件分布不是每帧分布）：']
        for stage in ['HomeCard.measure', 'HomeCard.place', 'VideoCard.compose', 'LearningHero.compose',
                      'TextLayout:initLayout', 'AndroidOwner:measureAndLayout', 'Compose:recompose']:
            a, b = [components[v]['events'].get(stage, {'count': 0}) for v in ['baseline', 'optimized']]
            if a['count'] or b['count']:
                lines += [f'{stage}: {a} -> {b}']
        (destination / 'compose-comparison.json').write_text(json.dumps(components, ensure_ascii=False, indent=2), encoding='utf-8')
    (destination / "report.txt").write_text("\n".join(lines), encoding="utf-8")
    print("\n".join(lines))


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("before", type=Path); p.add_argument("after", type=Path); p.add_argument("destination", type=Path)
    p.add_argument('--pairing-audit',type=Path)
    args = p.parse_args()
    compare(args.before, args.after, args.destination,args.pairing_audit)
