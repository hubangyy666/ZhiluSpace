"""Validate StudyTimeTracker replay and native SQLite transaction evidence (stdlib only)."""
import argparse
import csv
import hashlib
import json
from collections import Counter, defaultdict
from pathlib import Path


def read_csv(path):
    with path.open(encoding="utf-8-sig", newline="") as source:
        return list(csv.DictReader(source))


def validate(directory):
    metadata = json.loads((directory / "metadata.json").read_text(encoding="utf-8-sig"))
    if (metadata["status"] != "completed" or metadata["mode"] != "controlled_sample_replay_real_disk_room"
            or metadata["device"]["debuggable"] or not metadata["keepScreenOn"]):
        raise ValueError("Incomplete run or incompatible measurement protocol")
    scenarios = {item["name"]: item for item in metadata["scenarios"]}
    rounds = metadata["rounds"]
    expected_keys = {(number, case) for number in range(1, rounds + 1) for case in scenarios}
    samples = read_csv(directory / "samples.csv")
    transactions = read_csv(directory / "transactions.csv")
    grouped_samples = defaultdict(list)
    for row in samples:
        for field in ("round", "tick", "logical_ms", "position_ms", "credit_ms", "valid_ms", "blocked_ms", "baseline_commits", "batched_commits"):
            row[field] = int(row[field])
        grouped_samples[row["round"], row["scenario"]].append(row)
    if set(grouped_samples) != expected_keys:
        raise ValueError("Sample scenario/round coverage mismatch")
    grouped_events = defaultdict(list)
    for row in transactions:
        for field in ("round", "sequence", "writes_in_transaction", "logical_ms"):
            row[field] = int(row[field])
        if ((row["round"], row["scenario"]) not in expected_keys or row["kind"] not in ("WRITE", "COMMIT")
                or row["strategy"] not in ("EVERY_VALID_TICK", "BATCH_10_SECONDS")
                or row["phase"] not in ("tick", "exit") or row["writes_in_transaction"] != 1):
            raise ValueError("Invalid native transaction event")
        grouped_events[row["round"], row["scenario"], row["strategy"], row["kind"]].append(row)
    outcomes = {(row["round"], row["scenario"]): row for row in metadata["outcomes"]}
    if len(outcomes) != len(metadata["outcomes"]) or set(outcomes) != expected_keys:
        raise ValueError("Outcome coverage mismatch")
    summaries = []
    for key in sorted(expected_keys):
        outcome = outcomes[key]
        case = scenarios[key[1]]
        rows = grouped_samples[key]
        if len(rows) != case["samples"] or [row["tick"] for row in rows] != list(range(1, len(rows) + 1)):
            raise ValueError(f"Missing/duplicate/reordered sample: {key}")
        credited = 0
        baseline_count = 0
        previous_time = 0
        trace = []
        for row in rows:
            if not 0 <= row["credit_ms"] <= 2000:
                raise ValueError("Invalid credited sample")
            credited += row["credit_ms"]
            baseline_count += row["credit_ms"] > 0
            if row["valid_ms"] != credited or row["baseline_commits"] != baseline_count:
                raise ValueError(f"Per-tick credit/persistence mismatch: {key}")
            if row["logical_ms"] <= previous_time or any(row[name] not in ("true", "false") for name in ("playing", "foreground", "screen_on")):
                raise ValueError("Invalid replay input")
            trace.append("|".join((str(row["logical_ms"] - previous_time), str(row["position_ms"]),
                                   row["playing"], row["foreground"], row["screen_on"], row["speed"])))
            previous_time = row["logical_ms"]
        if hashlib.sha256("\n".join(trace).encode("utf-8")).hexdigest() != case["traceSha256"]:
            raise ValueError("Replay trace fingerprint mismatch")
        if credited != case["expectedValidMs"] or rows[-1]["blocked_ms"] != case["expectedBlockedMs"]:
            raise ValueError("Scenario credit oracle mismatch")
        observed = {}
        for strategy, expected in (("EVERY_VALID_TICK", case["expectedBaselineCommits"]), ("BATCH_10_SECONDS", case["expectedBatchFinal"])):
            for kind in ("WRITE", "COMMIT"):
                events = grouped_events[key + (strategy, kind)]
                if len(events) != expected or [row["sequence"] for row in events] != list(range(1, expected + 1)):
                    raise ValueError(f"Missing/duplicate native SQL evidence: {key} {strategy} {kind}")
                if kind == "WRITE" and any("study_daily" not in row["sql"].lower() for row in events):
                    raise ValueError("Write event is not the business table")
                if kind == "COMMIT" and any(not row["sql"].strip().upper().startswith(("END", "COMMIT")) for row in events):
                    raise ValueError("Commit event does not contain a commit SQL statement")
            observed[strategy] = len(grouped_events[key + (strategy, "COMMIT")])
        batch_events = grouped_events[key + ("BATCH_10_SECONDS", "COMMIT")]
        before_stop = sum(row["phase"] == "tick" for row in batch_events)
        if before_stop != case["expectedBatchBeforeStop"] or rows[-1]["batched_commits"] != before_stop:
            raise ValueError("Before-exit transaction evidence mismatch")
        baseline_events = grouped_events[key + ("EVERY_VALID_TICK", "COMMIT")]
        if any(row["phase"] != "tick" for row in baseline_events):
            raise ValueError("Reference strategy unexpectedly wrote on exit")
        base_at_time = Counter(row["logical_ms"] for row in baseline_events)
        batch_at_time = Counter(row["logical_ms"] for row in batch_events if row["phase"] == "tick")
        base_total = batch_total = 0
        for row in rows:
            base_total += base_at_time[row["logical_ms"]]
            batch_total += batch_at_time[row["logical_ms"]]
            if (row["baseline_commits"], row["batched_commits"]) != (base_total, batch_total):
                raise ValueError("Sample counters do not match native commit timeline")
        expected_checks = {
            "validMs": case["expectedValidMs"], "blockedMs": case["expectedBlockedMs"],
            "baselineCommits": observed["EVERY_VALID_TICK"], "baselineWrites": observed["EVERY_VALID_TICK"],
            "batchFinal": observed["BATCH_10_SECONDS"], "batchWrites": observed["BATCH_10_SECONDS"],
            "batchBeforeStop": before_stop, "persistedBeforeStop": case["expectedPersistedBeforeStop"],
            "persistedAfterReopenBaseline": case["expectedValidMs"], "persistedAfterReopenBatch": case["expectedValidMs"],
            "queuedExitWrite": case["expectedValidMs"] > case["expectedPersistedBeforeStop"],
            "viewScopeCancelledBeforeExitWrite": True, "repeatStopDidNotWrite": True, "verified": True,
        }
        if metadata.get("exitScopeOrderVersion", 1) >= 2:
            expected_checks["viewScopeCancelledBeforeStop"] = key[1] == "short_exit_7"
        if any(outcome.get(name) != value for name, value in expected_checks.items()):
            raise ValueError(f"Final persistence/exit verification mismatch: {key}")
        baseline = observed["EVERY_VALID_TICK"]
        batch = observed["BATCH_10_SECONDS"]
        summaries.append({"round": key[0], "scenario": key[1], "samples": len(rows), "valid_ms": credited,
                          "baseline_transactions": baseline, "batch_before_exit": before_stop,
                          "batch_final_transactions": batch, "reduction_pct": (baseline - batch) / baseline * 100 if baseline else None,
                          "persisted_before_exit_ms": outcome["persistedBeforeStop"],
                          "persisted_after_reopen_ms": outcome["persistedAfterReopenBatch"]})
    return metadata, summaries, len(samples), len(transactions)


def report(directory):
    metadata, summaries, sample_count, event_count = validate(directory)
    rounds = metadata["rounds"]
    with (directory / "summary.csv").open("w", encoding="utf-8-sig", newline="") as target:
        writer = csv.DictWriter(target, fieldnames=list(summaries[0]))
        writer.writeheader(); writer.writerows(summaries)
    (directory / "summary.json").write_text(json.dumps({"metadata": metadata, "summary": summaries,
                                                       "verified_sample_rows": sample_count, "verified_native_sql_events": event_count}, ensure_ascii=False, indent=2), encoding="utf-8")
    device = metadata["device"]
    lines = ["知录空间 · 学习计时写入事务对照报告", f"设备：{device['manufacturer']} {device['model']} / Android {device['android']} / {device['environment']}",
             f"运行：{metadata['runId']}；{rounds}轮；{sample_count}条采样回放；{event_count}条原生SQL证据。",
             "测试跳过协程等待，回放构造的播放器快照/前台/亮屏状态和时钟；计时器及Room业务代码保持原实现。",
             "SQLite磁盘库真实执行写入：原生statement.step成功后记录study_daily DML和包含该写入的成功提交。",
             "下面的采样时间属于输入序列，不等于实际播放/等待了相同时长。业务写入事务次数不等于物理闪存写次数，也不是功耗结果。", "",
             "各轮结果：", "轮次 | 场景 | 有效毫秒 | 每有效采样落库事务 | 批量退出前/后事务 | 重开后有效毫秒 | 降幅"]
    for item in summaries:
        decrease = f"{item['reduction_pct']:.2f}%" if item["reduction_pct"] is not None else "—"
        lines.append(f"{item['round']} | {item['scenario']} | {item['valid_ms']} | {item['baseline_transactions']} | {item['batch_before_exit']}/{item['batch_final_transactions']} | {item['persisted_after_reopen_ms']} | {decrease}")
    lines.extend(["", "解释：continuous_600_1x/2x为600个有效1秒采样，验证600→60事务及相同600000ms累计。",
                  "exit_607在600000ms已落库后退出，另补7000ms；short_exit_7验证不足10秒退出也会落库。",
                  "退出检查先将尾数写入排队，再取消页面作用域，之后才放行应用级写入；版本2的short_exit_7还覆盖先取消页面作用域再调用stop。关闭并重开数据库核对，重复stop不增加事务。",
                  "mixed_60注入暂停、后台、息屏、进度停滞、前后拖动和倍速采样；delayed_tick_cap验证单次最多计2秒；no_valid_20验证无有效采样不写入。",
                  "原生SQLite证据、逐次采样和最终读回相互核对；任一缺失、重复、计数不符、尾数丢失或重复退出写入都会拒绝生成报告。",
                  "600→60的90%仅适用于该连续有效采样条件；短会话需要退出补写，比例可能不同。正常退出不等于进程被强杀或数据库写入失败时也绝不丢失。"])
    if device["environment"] == "emulator":
        lines.append("本次设备是模拟器；需要真机复测时保持相同采样轨迹和SQL统计口径。")
    text = "\n".join(lines) + "\n"
    (directory / "报告.txt").write_text(text, encoding="utf-8-sig")
    print(text)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=Path)
    report(parser.parse_args().directory)
