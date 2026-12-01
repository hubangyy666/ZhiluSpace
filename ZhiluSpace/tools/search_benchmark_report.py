"""Validate raw Android samples and produce reproducible P50/P95 reports (stdlib only)."""
import argparse
import csv
import json
import math
from collections import defaultdict
from pathlib import Path

METHODS = ("LIKE_ID", "FTS_ID", "FTS_BM25")


def percentile(values, proportion):
    """Nearest rank: 200 observations => P95 is the 190th, with no interpolation."""
    if not values or not 0 < proportion <= 1:
        raise ValueError("Invalid percentile input")
    ordered = sorted(values)
    return ordered[math.ceil(len(ordered) * proportion) - 1]


def statistics(values):
    return {"samples": len(values), "p50_ms": percentile(values, .50) / 1e6,
            "p95_ms": percentile(values, .95) / 1e6, "max_ms": max(values) / 1e6}


def load_samples(directory):
    metadata = json.loads((directory / "metadata.json").read_text(encoding="utf-8-sig"))
    if metadata["status"] != "completed" or metadata["device"]["debuggable"]:
        raise ValueError("Only completed, non-debuggable benchmark runs can be reported")
    datasets = {item["totalRows"]: item for item in metadata["datasets"]}
    if set(datasets) != set(metadata["sizes"]):
        raise ValueError("Dataset coverage mismatch")
    for item in datasets.values():
        if not item.get("validatedBefore") or not item.get("validatedAfter"):
            raise ValueError("Missing before/after correctness verification")
    keywords = {item["text"]: item for item in metadata["keywords"]}
    repeats = metadata["iterationsPerKeywordPerMethod"]
    expected_counts = {(size, hit["keyword"]): (min(hit["notes"], metadata["limitPerTable"]),
                                                min(hit["subtitles"], metadata["limitPerTable"]))
                       for size, dataset in datasets.items() for hit in dataset["expectedHits"]}
    with (directory / "samples.csv").open(encoding="utf-8-sig", newline="") as source:
        rows = list(csv.DictReader(source))
    seen = set()
    for row in rows:
        for field in ("total_rows", "iteration", "order_in_pair", "duration_ns", "note_results", "subtitle_results"):
            row[field] = int(row[field])
        key = (row["total_rows"], row["keyword"], row["iteration"], row["method"])
        if (key in seen or key[0] not in datasets or key[1] not in keywords
                or not 0 <= key[2] < repeats or key[3] not in METHODS):
            raise ValueError(f"Unexpected/duplicate sample: {key}")
        seen.add(key)
        if (row["duration_ns"] <= 0 or row["category"] != keywords[key[1]]["category"]
                or (row["note_results"], row["subtitle_results"]) != expected_counts[key[:2]]
                or not 0 <= row["order_in_pair"] < len(METHODS)):
            raise ValueError(f"Invalid timing/result count/category: {key}")
    if len(seen) != len(datasets) * len(keywords) * repeats * len(METHODS):
        raise ValueError("Missing measured samples")
    order_groups = defaultdict(set)
    for row in rows:
        order_groups[row["total_rows"], row["keyword"], row["iteration"]].add(row["order_in_pair"])
    if any(orders != {0, 1, 2} for orders in order_groups.values()):
        raise ValueError("Invalid counterbalanced method order")
    return metadata, rows


def write_csv(path, rows):
    with path.open("w", encoding="utf-8-sig", newline="") as target:
        writer = csv.DictWriter(target, fieldnames=list(rows[0]))
        writer.writeheader()
        writer.writerows(rows)


def report(directory):
    metadata, rows = load_samples(directory)
    groups = defaultdict(list)
    for row in rows:
        for label in (row["keyword"], "CATEGORY:" + row["category"], "ALL_EQUAL_WEIGHT"):
            groups[row["total_rows"], label, row["method"]].append(row["duration_ns"])
    summaries = [{"total_rows": size, "query_group": label, "method": method, **statistics(values)}
                 for (size, label, method), values in sorted(groups.items())]
    by_key = {(row["total_rows"], row["query_group"], row["method"]): row for row in summaries}
    comparisons = []
    for size, label in sorted({(row["total_rows"], row["query_group"]) for row in summaries}):
        baseline = by_key[size, label, "LIKE_ID"]["p95_ms"]
        for method in METHODS[1:]:
            current = by_key[size, label, method]["p95_ms"]
            comparisons.append({"total_rows": size, "query_group": label, "method": method,
                                "like_p95_ms": baseline, "fts_p95_ms": current,
                                "p95_reduction_pct": (baseline - current) / baseline * 100})
    write_csv(directory / "summary.csv", summaries)
    write_csv(directory / "comparisons.csv", comparisons)
    (directory / "summary.json").write_text(json.dumps({"metadata": metadata, "summary": summaries,
                                                        "comparisons": comparisons}, ensure_ascii=False, indent=2), encoding="utf-8")
    device = metadata["device"]
    environment = device["environment"]
    lines = ["知录空间 · FTS5 检索对照实验", f"运行编号：{metadata['runId']}",
             f"设备：{device['manufacturer']} {device['model']} / Android {device['android']} / {environment}",
             f"不可调试构建：{not device['debuggable']}；开始：{metadata['startedUtc']}；结束：{metadata['finishedUtc']}",
             f"每关键词/每方案：预热 {metadata['warmupsPerKeywordPerMethod']} 次，正式 {metadata['iterationsPerKeywordPerMethod']} 次。",
             "数据：构造数据，80%字幕、20%笔记；真实英文字幕片段叠加受控中文关键词，固定种子。",
             "关键词：缓存、协程(各10%)；二分查找、断点续传(各1%)；事务隔离、乐观更新(各0.1%)；量子纠缠、星际航行(0%)。",
             "查询：每张表最多50条，两表并行；计时包括预处理/Room调度/对象构建，不含300ms防抖、UI绘制或视频跳转。",
             "统计：P50/P95采用nearest-rank；ALL_EQUAL_WEIGHT合并8个关键词的等量样本（包含无结果），不是实际用户流量分布。",
             "LIKE_ID与FTS_ID排序均为id ASC；FTS_BM25复用应用当前SearchRepository及bm25排序，功能与LIKE不同，不能将差值全部归因于索引。",
             "全部命中行、索引行数、返回字段及top50在计时前后核对；计时逐次核对结果条数；没有删除慢样本。", "",
             "等权混合查询结果（毫秒；降幅为正表示更快，负表示更慢）：",
             "总条数 | 方案 | 样本数 | P50 | P95 | 相对LIKE的P95降幅"]
    for row in summaries:
        if row["query_group"] != "ALL_EQUAL_WEIGHT":
            continue
        baseline = by_key[row["total_rows"], "ALL_EQUAL_WEIGHT", "LIKE_ID"]["p95_ms"]
        delta = (baseline - row["p95_ms"]) / baseline * 100
        lines.append(f"{row['total_rows']} | {row['method']} | {row['samples']} | {row['p50_ms']:.3f} | {row['p95_ms']:.3f} | {delta:.1f}%")
    lines.extend(["", "分命中率结果（P95毫秒）：", "总条数 | 命中率 | LIKE_ID | FTS_ID | FTS_BM25"])
    for size in metadata["sizes"]:
        for category in ("common_10pct", "medium_1pct", "rare_0.1pct", "absent"):
            timings = [f"{by_key[size, 'CATEGORY:' + category, method]['p95_ms']:.3f}" for method in METHODS]
            lines.append(f"{size} | {category} | " + " | ".join(timings))
    lines.extend(["", "适用边界："])
    if environment == "emulator":
        lines.append("本次为模拟器结果，只用于验证流程及该模拟环境下的对照，不能作为手机真机性能数字。")
    else:
        lines.append("环境由ADB序列号/系统属性初判，physical_unverified仍需人工确认确为真机；仅代表本设备和本次条件。")
    if metadata["iterationsPerKeywordPerMethod"] < 200 or metadata["warmupsPerKeywordPerMethod"] < 20:
        lines.append("本次为缩短版流程检查，样本/预热不足默认正式配置，不能作为正式性能报告。")
    lines.extend(["预热测试不代表冷缓存；只覆盖受控中文查询，不代表任意英文前缀或中文输入。",
                  "脚本没有锁定CPU频率或控制其他应用负载；元数据记录电量、温度和热状态，正式结论应在同一真机复测至少3次。",
                  "不同排序的FTS_BM25与LIKE不能解释为同等相关性排序的纯索引加速。",
                  "如果某类查询没有收益，应保留该结果，不能只挑最快关键词作为整体收益。", "",
                  "当前可直接使用的简历表述：",
                  f"基于 Room FTS5 实现字幕与笔记离线全文检索，构建最高{max(metadata['sizes']):,}条数据的可复现对照测试，支持搜索结果定位视频时间点。",
                  "真机复测后：完整检索P95取FTS_BM25；同排序索引对比取FTS_ID vs LIKE_ID，两项应分开表述。"])
    content = "\n".join(lines) + "\n"
    (directory / "报告.txt").write_text(content, encoding="utf-8-sig")
    print(content)


def self_test():
    assert percentile(list(range(1, 201)), .95) == 190
    assert percentile([5], .95) == 5
    assert percentile([9, 1, 5, 7], .50) == 5
    assert statistics([1_000_000, 2_000_000])["p95_ms"] == 2
    try:
        percentile([], .95)
    except ValueError:
        pass
    else:
        raise AssertionError("Empty percentile must fail")
    print("Report percentile checks passed")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=Path, nargs="?")
    parser.add_argument("--self-test", action="store_true")
    args = parser.parse_args()
    if args.self_test:
        self_test()
    elif args.directory:
        report(args.directory)
    else:
        parser.error("Provide raw report directory or --self-test")
