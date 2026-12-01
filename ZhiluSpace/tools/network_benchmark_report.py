"""Validate complete raw network runs and compare pooled nearest-rank P95 values."""
import argparse
import csv
import json
import math
from collections import Counter, defaultdict
from pathlib import Path

CASES = ("cold_subtitles_3", "cached_subtitles_during_miss", "same_video_refresh_8", "same_subtitle_failure_8")
RETURNS = dict(zip(CASES, (3, 1, 8, 0)))
LABELS = dict(zip(CASES, ("3门课程冷字幕全部就绪", "慢请求期间读取已缓存字幕", "8路相同详情刷新", "8路相同字幕失败")))


def read_csv(path):
    with path.open(encoding="utf-8-sig", newline="") as handle:
        return list(csv.DictReader(handle))


def load_run(raw):
    raw = Path(raw)
    metadata = json.loads((raw / "metadata.json").read_text(encoding="utf-8-sig"))
    assert metadata["status"] == "complete" and metadata["protocolVersion"] == 1, "Incomplete/wrong protocol"
    assert metadata["variant"] in ("baseline", "optimized")
    assert tuple(metadata["scenarios"]) == CASES
    rows, http = read_csv(raw / "samples.csv"), read_csv(raw / "http.csv")
    keys = set()
    groups = defaultdict(list)
    call_counts = Counter()
    for row in rows:
        key = (int(row["round"]), int(row["delay_ms"]), row["scenario"], int(row["iteration"]))
        assert key not in keys, f"Duplicate sample {key}"
        keys.add(key)
        assert row["correct"] == "true" and int(row["elapsed_ns"]) > 0
        assert int(row["returned"]) == RETURNS[key[2]]
        count = int(row["requests"])
        assert count == int(row["client_calls"])
        expected = 3 if key[2] == CASES[0] else 1 if key[2] == CASES[1] else None
        if expected is not None:
            assert count == expected
        elif metadata["variant"] == "baseline":
            assert count == 8
        elif key[1] > 0:
            assert count == 1, "Delayed concurrent requests were not coalesced"
        else:
            assert 1 <= count <= 8  # zero-delay requests can complete before another caller joins
        groups[(key[1], key[2])].append(row)
        call_counts[key] = count
    expected_keys = {(r, d, s, i) for r in range(1, metadata["rounds"] + 1)
                     for d in metadata["delaysMs"] for s in CASES for i in range(metadata["iterations"])}
    assert keys == expected_keys and len(rows) == metadata["rows"], "Missing/extra samples"
    http_counts = Counter()
    for row in http:
        key = (int(row["round"]), int(row["delay_ms"]), row["scenario"], int(row["iteration"]))
        assert key in keys and row["failed"] == "false"
        elapsed, headers = int(row["elapsed_ns"]), int(row["headers_ns"])
        assert 0 < headers <= elapsed
        assert headers >= key[1] * 1_000_000 - 2_000_000, "Response delay was not applied"
        assert row["path"].startswith("/api/videos/")
        http_counts[key] += 1
    assert call_counts == http_counts, "Client/server HTTP counts differ"
    assert len(metadata["corpus"]) == 3 and all(c["cues"] > 0 and len(c["sha256"]) == 64 for c in metadata["corpus"])
    return metadata, groups


def percentile(values, quantile):
    ordered = sorted(values)
    return ordered[math.ceil(quantile * len(ordered)) - 1]


def summarize(raw):
    metadata, groups = load_run(raw)
    summaries = []
    for (delay, scenario), rows in sorted(groups.items()):
        nanos = [int(row["elapsed_ns"]) for row in rows]
        counts = [int(row["requests"]) for row in rows]
        summaries.append(dict(delay_ms=delay, scenario=scenario, samples=len(rows),
                              p50_ms=percentile(nanos, .5) / 1e6, p95_ms=percentile(nanos, .95) / 1e6,
                              min_ms=min(nanos) / 1e6, max_ms=max(nanos) / 1e6,
                              requests_min=min(counts), requests_max=max(counts), requests_total=sum(counts)))
    write_csv(Path(raw) / "summary.csv", summaries)
    (Path(raw) / "summary.json").write_text(json.dumps(summaries, ensure_ascii=False, indent=2), encoding="utf-8")
    per_round = []
    for (delay, scenario), rows in sorted(groups.items()):
        for round_index in range(1, metadata["rounds"] + 1):
            subset = [int(row["elapsed_ns"]) for row in rows if int(row["round"]) == round_index]
            per_round.append(dict(round=round_index, delay_ms=delay, scenario=scenario,
                                  samples=len(subset), p50_ms=percentile(subset, .5) / 1e6,
                                  p95_ms=percentile(subset, .95) / 1e6))
    write_csv(Path(raw) / "per_round.csv", per_round)
    lines = [f"网络加载对照：{metadata['variant']} / {metadata['device']['environment']}",
             "口径：真实 loopback HTTP + 固定响应头延迟 + 正式 Repository / Room / FTS。",
             f"响应头延迟组：{metadata['delaysMs']}ms；0ms 不注入延迟。不是互联网 RTT 或视频首帧。",
             f"{metadata['rounds']}轮 × 每场景{metadata['iterations']}次；预热不计入；P95为原始样本合并后的nearest-rank。"]
    for row in summaries:
        lines.append(f"{row['delay_ms']}ms | {LABELS[row['scenario']]} | n={row['samples']} | "
                     f"P95={row['p95_ms']:.3f}ms | 请求/次={row['requests_min']}~{row['requests_max']}")
    (Path(raw) / "report.txt").write_text("\n".join(lines) + "\n", encoding="utf-8")
    print("\n".join(lines))
    return metadata, summaries


def write_csv(path, rows):
    with path.open("w", encoding="utf-8-sig", newline="") as handle:
        writer = csv.DictWriter(handle, fieldnames=list(rows[0]))
        writer.writeheader()
        writer.writerows(rows)


def compare(baseline_raw, optimized_raw, destination):
    before_meta, before = summarize(baseline_raw)
    after_meta, after = summarize(optimized_raw)
    assert (before_meta["variant"], after_meta["variant"]) == ("baseline", "optimized")
    for field in ("protocolVersion", "rounds", "iterations", "warmups", "delaysMs", "scenarios", "corpus", "device", "okhttpMaxRequestsPerHost"):
        assert before_meta[field] == after_meta[field], f"Unequal condition: {field}"
    # 测试协议、语料解析和 DAO 没有悄悄改变；正式 Repository 和注入容器允许不同。
    hashes = []
    for raw in (baseline_raw, optimized_raw):
        hashes.append({item["path"]: item["sha256"] for item in json.loads(
            (Path(raw).parent / "source_hashes.json").read_text(encoding="utf-8-sig"))})
    for path in ("app/src/androidTest/java/com/zhilu/space/network/NetworkLoadingBenchmarkTest.kt",
                 "app/src/benchmark/java/com/zhilu/space/benchmark/NetworkBenchmarkDatabase.kt",
                 "app/build.gradle.kts", "gradle/libs.versions.toml",
                 "app/src/main/java/com/zhilu/space/data/local/dao/ContentDaos.kt",
                 "app/src/main/java/com/zhilu/space/data/local/dao/InteractionDaos.kt",
                 "app/src/main/java/com/zhilu/space/data/local/FtsSchema.kt",
                 "app/src/main/java/com/zhilu/space/data/local/entity/Entities.kt",
                 "app/src/main/java/com/zhilu/space/data/remote/ApiService.kt",
                 "app/src/main/java/com/zhilu/space/data/remote/dto/Dtos.kt",
                 "app/src/main/java/com/zhilu/space/util/CjkTokenizer.kt",
                 "app/src/main/java/com/zhilu/space/util/SrtParser.kt"):
        assert hashes[0][path] == hashes[1][path], f"Changed control source: {path}"
    by_key = {(row["delay_ms"], row["scenario"]): row for row in after}
    comparisons = []
    for row in before:
        other = by_key[(row["delay_ms"], row["scenario"])]
        comparisons.append(dict(delay_ms=row["delay_ms"], scenario=row["scenario"], samples_each=row["samples"],
                                baseline_p95_ms=row["p95_ms"], optimized_p95_ms=other["p95_ms"],
                                reduction_pct=(row["p95_ms"] - other["p95_ms"]) / row["p95_ms"] * 100,
                                baseline_requests_min=row["requests_min"], baseline_requests_max=row["requests_max"],
                                optimized_requests_min=other["requests_min"], optimized_requests_max=other["requests_max"]))
    destination = Path(destination)
    destination.mkdir(parents=True, exist_ok=True)
    write_csv(destination / "comparison.csv", comparisons)
    (destination / "comparison.json").write_text(json.dumps(comparisons, ensure_ascii=False, indent=2), encoding="utf-8")
    text = ["知录空间 · 网络加载优化前后对照", "设备与数据条件一致；生产旧代码/新代码分别构建，测试协议与语料哈希一致。",
            "每个P95来自同条件全部原始样本，保留慢样本和负收益；未锁CPU或控制全部后台负载。"]
    for row in comparisons:
        text.append(f"{row['delay_ms']}ms | {LABELS[row['scenario']]} | n={row['samples_each']} | "
                    f"P95 {row['baseline_p95_ms']:.3f} → {row['optimized_p95_ms']:.3f}ms | {row['reduction_pct']:.1f}% | "
                    f"请求/次 {row['baseline_requests_min']}~{row['baseline_requests_max']} → "
                    f"{row['optimized_requests_min']}~{row['optimized_requests_max']}")
    text += ["收益是客户端锁等待/重复请求减少，不是把单条网络链路RTT变快。",
             "cached场景从冷请求已到服务器时开始，计缓存调用返回；冷请求完整完成后再做正确性校验。",
             "3课程场景计三组字幕全部取回并写入Room/FTS；不包含Compose绘制/视频首帧。",
             "8路场景为构造并发压力输入，不代表真实用户流量；OkHttp每host并发上限仍为默认5。"]
    (destination / "report.txt").write_text("\n".join(text) + "\n", encoding="utf-8")
    print("\n".join(text))


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("paths", nargs="+")
    parser.add_argument("--compare", action="store_true")
    options = parser.parse_args()
    if options.compare:
        assert len(options.paths) == 3
        compare(*options.paths)
    else:
        assert len(options.paths) == 1
        summarize(options.paths[0])
