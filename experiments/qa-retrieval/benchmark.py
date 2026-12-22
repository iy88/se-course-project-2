#!/usr/bin/env python3
"""Offline, reproducible evaluation of authorized QA retrieval traces.

The script never calls models, storage or network services and never reads .env files.
It consumes explicit trace JSONL and human label JSONL files, sweeps rerank thresholds
(and optional history weights when raw RRF terms are present), and reports metrics by
model, mode and category. It never selects or recommends a production threshold.
"""
from __future__ import annotations

import argparse
import json
import math
import sys
from collections import Counter, defaultdict
from pathlib import Path
from typing import Any

CATEGORIES = (
    "multi_turn",
    "composite",
    "switch",
    "weak_relevance",
    "multimodal",
    "missing_evidence",
)
STAGES = ("plan", "embed", "search", "rerank", "media", "generate")
TOKEN_FIELDS = (
    "plan_input",
    "plan_output",
    "query_input",
    "rerank_input",
    "generation_input",
    "generation_output",
    "generation_cache_hit",
)
REAL_EXECUTION = {"real_provider", "replay_real_trace"}


def parse_args(argv: list[str]) -> argparse.Namespace:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--traces", required=True, type=Path, help="Authorized trace JSONL")
    parser.add_argument("--labels", type=Path, help="Human label JSONL keyed by question_id")
    parser.add_argument("--out", required=True, type=Path, help="Output directory for report.json/report.md")
    parser.add_argument("--thresholds", default="auto",
                        help="Comma list in [0,1], or 'auto' from recorded rerank scores; uncalibrated always included")
    parser.add_argument("--history-weights", default="0.0,0.25,0.5",
                        help="Comma list in [0,1] for pre-rerank history vector sweep when rrf_terms exist")
    parser.add_argument("--ks", default="1,3,4,8", help="Recall@k cut-offs, comma list of positive integers")
    parser.add_argument("--min-valid", type=int, default=30, help="Minimum valid non-warmup successful samples per group")
    parser.add_argument("--top-k", type=int, default=4, help="Evidence selection size used for coverage/citation")
    return parser.parse_args(argv)


def read_jsonl(path: Path) -> list[dict[str, Any]]:
    rows: list[dict[str, Any]] = []
    with path.open("r", encoding="utf-8") as handle:
        for number, line in enumerate(handle, start=1):
            text = line.strip()
            if not text:
                continue
            try:
                value = json.loads(text)
            except json.JSONDecodeError as error:
                raise ValueError(f"{path}:{number}: invalid JSON: {error}") from error
            if not isinstance(value, dict):
                raise ValueError(f"{path}:{number}: each trace/label line must be a JSON object")
            rows.append(value)
    return rows


def parse_thresholds(raw: str, traces: list[dict[str, Any]]) -> list[float | None]:
    values: list[float | None] = [None]
    if raw.strip().lower() == "auto":
        recorded = sorted({float(candidate["rerank_score"]) for row in traces
                           for candidate in row.get("retrieved", [])
                           if isinstance(candidate, dict)
                           and isinstance(candidate.get("rerank_score"), (int, float))
                           and math.isfinite(float(candidate["rerank_score"]))})
        values.extend(recorded)
        if not recorded:
            values.append(0.0)
        return values
    for part in raw.split(","):
        token = part.strip()
        if not token or token.lower() in {"uncalibrated", "none", "legacy"}:
            continue
        try:
            value = float(token)
        except ValueError as error:
            raise ValueError(f"invalid threshold value: {token!r}") from error
        if not math.isfinite(value) or value < 0.0 or value > 1.0:
            raise ValueError(f"threshold must be within [0,1]: {token!r}")
        if value not in values:
            values.append(value)
    return values


def parse_ratios(raw: str, label: str) -> list[float]:
    values: list[float] = []
    for part in raw.split(","):
        token = part.strip()
        if not token:
            continue
        try:
            value = float(token)
        except ValueError as error:
            raise ValueError(f"invalid {label}: {token!r}") from error
        if not math.isfinite(value) or value < 0.0 or value > 1.0:
            raise ValueError(f"{label} must be within [0,1]: {token!r}")
        if value not in values:
            values.append(value)
    return values


def parse_ks(raw: str) -> list[int]:
    values: list[int] = []
    for part in raw.split(","):
        token = part.strip()
        if not token:
            continue
        try:
            value = int(token)
        except ValueError as error:
            raise ValueError(f"invalid k: {token!r}") from error
        if value < 1:
            raise ValueError(f"k must be positive: {token!r}")
        if value not in values:
            values.append(value)
    return sorted(values)


def percentile(values: list[float], p: float) -> float | None:
    if not values:
        return None
    ordered = sorted(values)
    index = max(0, math.ceil((p / 100.0) * len(ordered)) - 1)
    return round(ordered[index], 3)


def mean_defined(values: list[float | None]) -> float | None:
    defined = [value for value in values if value is not None]
    return round(sum(defined) / len(defined), 4) if defined else None


def ratio(numerator: int, denominator: int) -> float | None:
    return round(numerator / denominator, 4) if denominator > 0 else None


def label_for(row: dict[str, Any], labels: dict[str, dict[str, Any]]) -> dict[str, Any] | None:
    question_id = row.get("question_id")
    if isinstance(question_id, str) and question_id in labels:
        return labels[question_id]
    embedded = row.get("labels")
    return embedded if isinstance(embedded, dict) else None


def validate_row(row: dict[str, Any]) -> list[str]:
    problems: list[str] = []
    for key in ("question_id", "model", "mode", "category", "status"):
        if not isinstance(row.get(key), str) or not row[key].strip():
            problems.append(f"missing {key}")
    if row.get("category") not in CATEGORIES and isinstance(row.get("category"), str):
        problems.append(f"unknown category {row.get('category')!r}")
    if row.get("status") not in {"ok", "error", "timeout"}:
        problems.append(f"unknown status {row.get('status')!r}")
    retrieved = row.get("retrieved", [])
    if not isinstance(retrieved, list):
        problems.append("retrieved must be a list")
    else:
        for candidate in retrieved:
            if not isinstance(candidate, dict) or not isinstance(candidate.get("evidence_id"), str):
                problems.append("retrieved entries require evidence_id")
                break
    return problems


def validate_labels(label: dict[str, Any]) -> list[str]:
    problems: list[str] = []
    for key in ("relevant_evidence_ids", "required_facts", "cited_evidence_ids"):
        if key in label and not isinstance(label[key], list):
            problems.append(f"{key} must be a list")
    if "fact_evidence" in label and not isinstance(label["fact_evidence"], dict):
        problems.append("fact_evidence must be an object")
    return problems


def pre_rerank_order(row: dict[str, Any], history_weight: float | None) -> tuple[list[dict[str, Any]], bool]:
    candidates = [candidate for candidate in row.get("retrieved", []) if isinstance(candidate, dict)]
    if history_weight is not None:
        with_terms = [candidate for candidate in candidates
                      if isinstance(candidate.get("rrf_terms"), list) and candidate["rrf_terms"]]
        if with_terms and len(with_terms) == len(candidates):
            scored = []
            for candidate in candidates:
                score = 0.0
                for term in candidate["rrf_terms"]:
                    if not isinstance(term, dict):
                        continue
                    rank = term.get("rank")
                    if not isinstance(rank, int) or rank < 1:
                        continue
                    factor = history_weight if term.get("historical") is True else 1.0
                    score += factor / (60.0 + rank)
                scored.append((score, candidate))
            scored.sort(key=lambda item: (-item[0], item[1]["evidence_id"]))
            return [candidate for _, candidate in scored], True
    scored = []
    for index, candidate in enumerate(candidates):
        value = candidate.get("rrf_score")
        key = float(value) if isinstance(value, (int, float)) and math.isfinite(float(value)) else float(-index)
        scored.append((key, index, candidate))
    scored.sort(key=lambda item: (-item[0], item[1]))
    return [candidate for _, _, candidate in scored], False


def post_rerank_order(candidates: list[dict[str, Any]], threshold: float | None) -> list[dict[str, Any]]:
    filtered: list[tuple[float, int, dict[str, Any]]] = []
    for index, candidate in enumerate(candidates):
        score = candidate.get("rerank_score")
        numeric = float(score) if isinstance(score, (int, float)) and math.isfinite(float(score)) else None
        if threshold is not None and (numeric is None or numeric < threshold):
            continue
        filtered.append((numeric if numeric is not None else float("-inf"), index, candidate))
    filtered.sort(key=lambda item: (-item[0], item[1]))
    return [candidate for _, _, candidate in filtered]


def select_evidence(candidates: list[dict[str, Any]], label: dict[str, Any],
                    max_count: int) -> list[str]:
    required = [str(fact) for fact in label.get("required_facts", [])]
    fact_evidence = label.get("fact_evidence", {}) if isinstance(label.get("fact_evidence"), dict) else {}
    selected: list[str] = []
    for fact in required:
        if len(selected) >= max_count:
            break
        ids = fact_evidence.get(fact, [])
        allowed = set(str(item) for item in ids) if isinstance(ids, list) else set()
        for candidate in candidates:
            evidence_id = candidate["evidence_id"]
            if evidence_id in selected:
                continue
            facts = candidate.get("facts", [])
            if evidence_id in allowed or (isinstance(facts, list) and fact in facts):
                selected.append(evidence_id)
                break
    for candidate in candidates:
        if len(selected) >= max_count:
            break
        evidence_id = candidate["evidence_id"]
        if evidence_id not in selected:
            selected.append(evidence_id)
    return selected


def recall_at(order: list[dict[str, Any]], relevant: set[str], k: int) -> float | None:
    if not relevant:
        return None
    hits = sum(1 for candidate in order[:k] if candidate["evidence_id"] in relevant)
    return round(hits / len(relevant), 4)


def mrr_at(order: list[dict[str, Any]], relevant: set[str], k: int) -> float | None:
    if not relevant:
        return None
    for index, candidate in enumerate(order[:k], start=1):
        if candidate["evidence_id"] in relevant:
            return round(1.0 / index, 4)
    return 0.0


def coverage_of(selected: list[str], label: dict[str, Any],
                candidates: list[dict[str, Any]]) -> float | None:
    required = [str(fact) for fact in label.get("required_facts", [])]
    if not required:
        return None
    fact_evidence = label.get("fact_evidence", {}) if isinstance(label.get("fact_evidence"), dict) else {}
    covered = 0
    for fact in required:
        ids = set(str(item) for item in fact_evidence.get(fact, [])) if isinstance(
            fact_evidence.get(fact), list) else set()
        matched = any(evidence_id in ids for evidence_id in selected)
        if not matched:
            matched = any(candidate["evidence_id"] in selected
                          and isinstance(candidate.get("facts"), list)
                          and fact in candidate["facts"] for candidate in candidates)
        if matched:
            covered += 1
    return round(covered / len(required), 4)


def citation_precision(row: dict[str, Any], label: dict[str, Any]) -> float | None:
    cited = row.get("cited_evidence_ids")
    if not isinstance(cited, list):
        cited = label.get("cited_evidence_ids")
    if not isinstance(cited, list) or not cited:
        return None
    relevant = set(str(item) for item in label.get("relevant_evidence_ids", []))
    return round(sum(1 for item in cited if str(item) in relevant) / len(cited), 4)


def evaluate_sample(row: dict[str, Any], label: dict[str, Any], threshold: float | None,
                    ks: list[int], top_k: int, history_weight: float | None = None) -> dict[str, Any]:
    raw = [candidate for candidate in row.get("retrieved", []) if isinstance(candidate, dict)]
    pre_order, history_applied = pre_rerank_order(row, history_weight)
    post_order = post_rerank_order(raw, threshold)
    relevant = set(str(item) for item in label.get("relevant_evidence_ids", []))
    selected = select_evidence(post_order, label, top_k)
    result: dict[str, Any] = {
        "history_sweep_applied": history_applied,
        "coverage": coverage_of(selected, label, post_order),
        "citation_precision": citation_precision(row, label),
        "rerank_gain_recall_at_4": None,
        "rerank_gain_mrr_at_4": None,
    }
    for k in ks:
        result[f"recall@{k}"] = recall_at(post_order, relevant, k)
    pre_recall = recall_at(pre_order, relevant, min(top_k, 4))
    post_recall = recall_at(post_order, relevant, min(top_k, 4))
    if pre_recall is not None and post_recall is not None:
        result["rerank_gain_recall_at_4"] = round(post_recall - pre_recall, 4)
    pre_mrr = mrr_at(pre_order, relevant, min(top_k, 4))
    post_mrr = mrr_at(post_order, relevant, min(top_k, 4))
    if pre_mrr is not None and post_mrr is not None:
        result["rerank_gain_mrr_at_4"] = round(post_mrr - pre_mrr, 4)
    result["pre_recall@4"] = pre_recall
    result["pre_mrr@4"] = pre_mrr
    return result


def latency_summary(rows: list[dict[str, Any]]) -> dict[str, Any]:
    ttft = [float(row["ttft_ms"]) for row in rows
            if isinstance(row.get("ttft_ms"), (int, float)) and math.isfinite(float(row["ttft_ms"]))]
    summary: dict[str, Any] = {
        "ttft_ms": {
            "p50": percentile(ttft, 50),
            "p95": percentile(ttft, 95),
            "known_n": len(ttft),
        }
    }
    for stage in STAGES:
        values = []
        for row in rows:
            stage_map = row.get("stage_ms")
            if not isinstance(stage_map, dict):
                continue
            value = stage_map.get(stage)
            if isinstance(value, (int, float)) and math.isfinite(float(value)):
                values.append(float(value))
        summary[stage] = {
            "p50": percentile(values, 50),
            "p95": percentile(values, 95),
            "known_n": len(values),
        }
    return summary


def token_summary(rows: list[dict[str, Any]]) -> dict[str, Any]:
    summary: dict[str, Any] = {}
    for field in TOKEN_FIELDS:
        values = []
        for row in rows:
            token_map = row.get("tokens")
            if not isinstance(token_map, dict):
                continue
            value = token_map.get(field)
            if isinstance(value, (int, float)) and math.isfinite(float(value)):
                values.append(float(value))
        summary[field] = {
            "sum": round(sum(values), 3) if values else None,
            "mean": round(sum(values) / len(values), 3) if values else None,
            "known_n": len(values),
            "unknown_n": len(rows) - len(values),
        }
    return summary


def threshold_key(threshold: float | None) -> str:
    return "uncalibrated" if threshold is None else f"{threshold:g}"


def compute_group(rows: list[dict[str, Any]], labels: dict[str, dict[str, Any]],
                  thresholds: list[float | None], history_weights: list[float],
                  ks: list[int], top_k: int, min_valid: int) -> dict[str, Any]:
    valid_rows = []
    warmup_n = 0
    failure_n = 0
    failure_codes: Counter[str] = Counter()
    missing_labels = 0
    provenance = Counter()
    for row in rows:
        provenance[str(row.get("execution_evidence", "unknown"))] += 1
        if row.get("warmup") is True:
            warmup_n += 1
            continue
        if row.get("status") != "ok":
            failure_n += 1
            failure_codes[str(row.get("failure_code") or row.get("status"))] += 1
            continue
        label = label_for(row, labels)
        if label is None:
            missing_labels += 1
            continue
        valid_rows.append((row, label))
    group: dict[str, Any] = {
        "valid_n": len(valid_rows),
        "warmup_n": warmup_n,
        "failure_n": failure_n,
        "failure_codes": dict(sorted(failure_codes.items())),
        "missing_labels_n": missing_labels,
        "execution_provenance": dict(sorted(provenance.items())),
        "latency": latency_summary([row for row, _ in valid_rows]),
        "tokens": token_summary([row for row, _ in valid_rows]),
        "thresholds": [],
        "history_weights": [],
    }
    for threshold in thresholds:
        sample_metrics = [evaluate_sample(row, label, threshold, ks, top_k)
                          for row, label in valid_rows]
        entry: dict[str, Any] = {"threshold": threshold_key(threshold)}
        for k in ks:
            entry[f"recall@{k}"] = mean_defined([item.get(f"recall@{k}") for item in sample_metrics])
        entry["coverage"] = mean_defined([item["coverage"] for item in sample_metrics])
        entry["citation_precision"] = mean_defined([item["citation_precision"] for item in sample_metrics])
        entry["rerank_gain_recall_at_4"] = mean_defined(
            [item["rerank_gain_recall_at_4"] for item in sample_metrics])
        entry["rerank_gain_mrr_at_4"] = mean_defined(
            [item["rerank_gain_mrr_at_4"] for item in sample_metrics])
        entry["defined_n"] = {
            "recall@4": sum(1 for item in sample_metrics if item.get("recall@4") is not None),
            "coverage": sum(1 for item in sample_metrics if item["coverage"] is not None),
            "citation_precision": sum(1 for item in sample_metrics if item["citation_precision"] is not None),
        }
        group["thresholds"].append(entry)
    history_samples = [evaluate_sample(row, label, None, ks, top_k, weight)
                       for row, label in valid_rows for weight in history_weights]
    if history_samples and any(item["history_sweep_applied"] for item in history_samples):
        for weight in history_weights:
            per_weight = [evaluate_sample(row, label, None, ks, top_k, weight)
                          for row, label in valid_rows]
            group["history_weights"].append({
                "history_weight": weight,
                "applied_n": sum(1 for item in per_weight if item["history_sweep_applied"]),
                "pre_recall@4": mean_defined([item["pre_recall@4"] for item in per_weight]),
                "pre_mrr@4": mean_defined([item["pre_mrr@4"] for item in per_weight]),
                "rerank_gain_recall_at_4": mean_defined(
                    [item["rerank_gain_recall_at_4"] for item in per_weight]),
            })
    else:
        group["history_weight_sweep_note"] = "not_applicable_missing_rrf_terms"
    group["group_threshold_met"] = len(valid_rows) >= min_valid
    group["execution_real"] = bool(provenance) and all(
        key in REAL_EXECUTION for key in provenance)
    group["formal_comparison"] = group["group_threshold_met"] and group["execution_real"]
    return group


def build_report(traces: list[dict[str, Any]], labels: dict[str, dict[str, Any]],
                 thresholds: list[float | None], history_weights: list[float], ks: list[int],
                 top_k: int, min_valid: int) -> dict[str, Any]:
    warnings: list[str] = []
    invalid_rows = []
    for index, row in enumerate(traces, start=1):
        problems = validate_row(row)
        if problems:
            invalid_rows.append({"row": index, "problems": problems})
    for question_id, label in labels.items():
        problems = validate_labels(label)
        if problems:
            invalid_rows.append({"label": question_id, "problems": problems})
    if invalid_rows:
        raise ValueError(f"invalid trace/label input: {invalid_rows[:5]}")
    provenance = Counter(str(row.get("execution_evidence", "unknown")) for row in traces)
    if any(key not in REAL_EXECUTION for key in provenance):
        if "synthetic" in provenance:
            warnings.append("SYNTHETIC_FIXTURE_NO_REAL_EXECUTION")
        else:
            warnings.append("REAL_EXECUTION_UNCONFIRMED")
        execution_status = "NO_REAL_EXECUTION" if "synthetic" in provenance or not provenance else "REAL_EXECUTION_UNCONFIRMED"
    else:
        execution_status = "REAL_EXECUTION_TRACE"
    grouped: dict[tuple[str, str, str], list[dict[str, Any]]] = defaultdict(list)
    by_model_mode: dict[tuple[str, str], list[dict[str, Any]]] = defaultdict(list)
    for row in traces:
        grouped[(row["model"], row["mode"], row["category"])].append(row)
        by_model_mode[(row["model"], row["mode"])].append(row)
    groups = []
    for (model, mode, category), rows in sorted(grouped.items()):
        group = compute_group(rows, labels, thresholds, history_weights, ks, top_k, min_valid)
        group.update({"model": model, "mode": mode, "category": category})
        groups.append(group)
    summaries = []
    for (model, mode), rows in sorted(by_model_mode.items()):
        summary = compute_group(rows, labels, thresholds, history_weights, ks, top_k, min_valid)
        category_groups = [group for group in groups
                           if group["model"] == model and group["mode"] == mode]
        missing_categories = sorted(set(CATEGORIES) - {group["category"] for group in category_groups})
        under_threshold = sorted(group["category"] for group in category_groups
                                 if not group["group_threshold_met"])
        summary.update({
            "model": model,
            "mode": mode,
            "missing_categories": missing_categories,
            "categories_under_threshold": under_threshold,
            "formal_comparison": summary["group_threshold_met"] and summary["execution_real"]
            and not missing_categories and not under_threshold,
        })
        summaries.append(summary)
    if any(group["missing_labels_n"] > 0 for group in groups):
        warnings.append("TRACE_ROWS_WITHOUT_LABELS")
    if any(group["valid_n"] < min_valid for group in groups):
        warnings.append(f"INSUFFICIENT_SAMPLES_LT_{min_valid}_PER_GROUP")
    return {
        "metadata": {
            "traces": len(traces),
            "labels": len(labels),
            "thresholds": [threshold_key(value) for value in thresholds],
            "history_weights": history_weights,
            "ks": ks,
            "top_k": top_k,
            "min_valid_per_group": min_valid,
            "execution_status": execution_status,
            "execution_provenance": dict(sorted(provenance.items())),
            "warnings": warnings,
            "threshold_selection": "not_performed_owner_must_decide",
            "real_execution": execution_status == "REAL_EXECUTION_TRACE",
        },
        "groups": groups,
        "summary_by_model_mode": summaries,
    }


def format_metric(value: float | None) -> str:
    return "NA" if value is None else f"{value:.4f}".rstrip("0").rstrip(".")


def render_markdown(report: dict[str, Any]) -> str:
    meta = report["metadata"]
    lines = [
        "# QA Retrieval Experiment Report",
        "",
        f"- Execution status: **{meta['execution_status']}**",
        f"- Trace rows: {meta['traces']}; labels: {meta['labels']}",
        f"- Thresholds swept: {', '.join(meta['thresholds'])} (no threshold is selected or recommended)",
        f"- Formal comparison requires >= {meta['min_valid_per_group']} valid non-warmup successful samples per group",
        f"- Warnings: {', '.join(meta['warnings']) if meta['warnings'] else 'none'}",
        "",
    ]
    lines.append("## Model/mode formal comparison status")
    lines.append("")
    lines.append("| Model | Mode | Valid | Warmup | Failures | Categories under >=N | Missing categories | Formal comparison |")
    lines.append("|---|---|---:|---:|---:|---|---|---|")
    for summary in report["summary_by_model_mode"]:
        lines.append(
            f"| {summary['model']} | {summary['mode']} | {summary['valid_n']} | {summary['warmup_n']} "
            f"| {summary['failure_n']} | {', '.join(summary['categories_under_threshold']) or 'none'} "
            f"| {', '.join(summary['missing_categories']) or 'none'} | {summary['formal_comparison']} |")
    lines.append("")
    lines.append("## Threshold sweep by model/mode/category")
    lines.append("")
    lines.append("| Model | Mode | Category | Threshold | Valid | Recall@4 | Coverage | Citation precision | Rerank gain Recall@4 | Rerank gain MRR@4 | Formal |")
    lines.append("|---|---|---|---|---:|---:|---:|---:|---:|---:|---|")
    for group in report["groups"]:
        for entry in group["thresholds"]:
            lines.append(
                f"| {group['model']} | {group['mode']} | {group['category']} | {entry['threshold']} "
                f"| {group['valid_n']} | {format_metric(entry.get('recall@4'))} "
                f"| {format_metric(entry.get('coverage'))} | {format_metric(entry.get('citation_precision'))} "
                f"| {format_metric(entry.get('rerank_gain_recall_at_4'))} "
                f"| {format_metric(entry.get('rerank_gain_mrr_at_4'))} | {group['formal_comparison']} |")
    lines.append("")
    lines.append("## Latency and tokens by group (valid non-warmup samples)")
    lines.append("")
    lines.append("| Model | Mode | Category | Valid | TTFT p50 | TTFT p95 | Plan p95 | Embed p95 | Search p95 | Rerank p95 | Media p95 | Generate p95 | Tokens input sum | Tokens output sum | Failures |")
    lines.append("|---|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|")
    for group in report["groups"]:
        latency = group["latency"]
        tokens = group["tokens"]
        lines.append(
            f"| {group['model']} | {group['mode']} | {group['category']} | {group['valid_n']} "
            f"| {format_metric(latency['ttft_ms']['p50'])} | {format_metric(latency['ttft_ms']['p95'])} "
            f"| {format_metric(latency['plan']['p95'])} | {format_metric(latency['embed']['p95'])} "
            f"| {format_metric(latency['search']['p95'])} | {format_metric(latency['rerank']['p95'])} "
            f"| {format_metric(latency['media']['p95'])} | {format_metric(latency['generate']['p95'])} "
            f"| {format_metric(tokens['generation_input']['sum'])} | {format_metric(tokens['generation_output']['sum'])} "
            f"| {group['failure_n']} |")
    lines.append("")
    lines.append("## Stage latency p50/p95 by group (ms)")
    lines.append("")
    lines.append("| Model | Mode | Category | Stage | p50 | p95 | Known n |")
    lines.append("|---|---|---|---|---:|---:|---:|")
    for group in report["groups"]:
        latency = group["latency"]
        lines.append(f"| {group['model']} | {group['mode']} | {group['category']} | ttft "
                     f"| {format_metric(latency['ttft_ms']['p50'])} | {format_metric(latency['ttft_ms']['p95'])} "
                     f"| {latency['ttft_ms']['known_n']} |")
        for stage in STAGES:
            item = latency[stage]
            lines.append(f"| {group['model']} | {group['mode']} | {group['category']} | {stage} "
                         f"| {format_metric(item['p50'])} | {format_metric(item['p95'])} | {item['known_n']} |")
    lines.append("")
    lines.append("## Token details by group (sum of known values; unknown is not zero)")
    lines.append("")
    lines.append("| Model | Mode | Category | plan_input | plan_output | query_input | rerank_input | generation_input | generation_output | generation_cache_hit |")
    lines.append("|---|---|---|---:|---:|---:|---:|---:|---:|---:|")
    for group in report["groups"]:
        tokens = group["tokens"]
        lines.append(
            f"| {group['model']} | {group['mode']} | {group['category']} "
            f"| {format_metric(tokens['plan_input']['sum'])} "
            f"| {format_metric(tokens['plan_output']['sum'])} "
            f"| {format_metric(tokens['query_input']['sum'])} "
            f"| {format_metric(tokens['rerank_input']['sum'])} "
            f"| {format_metric(tokens['generation_input']['sum'])} "
            f"| {format_metric(tokens['generation_output']['sum'])} "
            f"| {format_metric(tokens['generation_cache_hit']['sum'])} |")
    lines.append("")
    lines.append("## Failure and warmup details")
    lines.append("")
    lines.append("| Model | Mode | Category | Warmup | Failures | Failure codes | Missing labels | Provenance |")
    lines.append("|---|---|---|---:|---:|---|---:|---|")
    for group in report["groups"]:
        lines.append(
            f"| {group['model']} | {group['mode']} | {group['category']} | {group['warmup_n']} "
            f"| {group['failure_n']} | {json.dumps(group['failure_codes'], ensure_ascii=False)} "
            f"| {group['missing_labels_n']} | {json.dumps(group['execution_provenance'], ensure_ascii=False)} |")
    lines.append("")
    lines.append("## History weight sweep (recorded rrf_terms only)")
    lines.append("")
    lines.append("| Model | Mode | Category | History weight | Applied | Pre-rerank Recall@4 | Pre-rerank MRR@4 | Rerank gain Recall@4 |")
    lines.append("|---|---|---|---:|---:|---:|---:|---:|")
    for group in report["groups"]:
        if not group["history_weights"]:
            lines.append(f"| {group['model']} | {group['mode']} | {group['category']} | - | 0 | NA | NA | NA |")
            continue
        for entry in group["history_weights"]:
            lines.append(
                f"| {group['model']} | {group['mode']} | {group['category']} | {entry['history_weight']} "
                f"| {entry['applied_n']} | {format_metric(entry['pre_recall@4'])} "
                f"| {format_metric(entry['pre_mrr@4'])} | {format_metric(entry['rerank_gain_recall_at_4'])} |")
    lines.append("")
    lines.append("Threshold and history-weight values are reported for owner review only; this report does not choose one.")
    lines.append("")
    return "\n".join(lines)


def main(argv: list[str]) -> int:
    args = parse_args(argv)
    if args.min_valid < 1:
        raise ValueError("--min-valid must be positive")
    if args.top_k < 1:
        raise ValueError("--top-k must be positive")
    traces = read_jsonl(args.traces)
    labels: dict[str, dict[str, Any]] = {}
    if args.labels is not None:
        for label in read_jsonl(args.labels):
            question_id = label.get("question_id")
            if not isinstance(question_id, str) or not question_id.strip():
                raise ValueError("label rows require question_id")
            if question_id in labels:
                raise ValueError(f"duplicate label for question_id {question_id}")
            labels[question_id] = label
    thresholds = parse_thresholds(args.thresholds, traces)
    history_weights = parse_ratios(args.history_weights, "history weight")
    ks = parse_ks(args.ks)
    report = build_report(traces, labels, thresholds, history_weights, ks, args.top_k, args.min_valid)
    args.out.mkdir(parents=True, exist_ok=True)
    (args.out / "report.json").write_text(json.dumps(report, ensure_ascii=False, indent=2, sort_keys=False),
                                          encoding="utf-8")
    (args.out / "report.md").write_text(render_markdown(report), encoding="utf-8")
    print(f"Wrote {args.out / 'report.json'} and {args.out / 'report.md'}")
    print(f"Execution status: {report['metadata']['execution_status']}")
    print(f"Warnings: {', '.join(report['metadata']['warnings']) or 'none'}")
    return 0


if __name__ == "__main__":
    try:
        raise SystemExit(main(sys.argv[1:]))
    except ValueError as error:
        print(f"error: {error}", file=sys.stderr)
        raise SystemExit(2)
