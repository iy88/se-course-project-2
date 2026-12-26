#!/usr/bin/env python3
"""Measure the live DashScope RAG service with its current indexed corpus."""

import argparse
import json
from pathlib import Path
import statistics
import time
from urllib.request import Request, urlopen

PROMPT = Path(__file__).with_name("question.txt").read_text(encoding="utf-8").strip()
QUESTIONS = [
    "2026 年秋季的软件工程实验可以在截止后多久补交，成绩上限是多少？",
    "图书馆研讨室能提前几天预约？迟到多久后时段会释放？",
    "GPU 实验机要提前多久预约？实验成果保留几天？",
    "软件工程实验成绩发布后几天内能申请复核？",
    "研讨室取消预约要提前多久，候补确认有几分钟？",
    "课程项目答辩中系统演示和教师提问各几分钟？",
]


def request(root, question):
    payload = {"prompt": PROMPT.format(question=question)}
    req = Request(root + "/api/ask", json.dumps(payload).encode(),
                  {"Content-Type": "application/json", "Accept": "text/event-stream"})
    start = time.perf_counter()
    timings = None
    first = None
    recall = None
    rerank = None
    characters = 0
    events = 0
    with urlopen(req, timeout=45) as response:
        if response.headers.get_content_type() != "text/event-stream":
            raise RuntimeError("The response is not SSE")
        event = ""
        for raw in response:
            line = raw.decode().rstrip("\r\n")
            if line.startswith("event:"):
                event = line[6:].strip()
            elif line.startswith("data:"):
                data = json.loads(line[5:])
                received = (time.perf_counter() - start) * 1000
                match event:
                    case "recall":
                        recall = len(data)
                    case "rerank":
                        rerank = len(data)
                    case "delta":
                        if first is None:
                            first = received
                        characters += len(data["text"])
                        events += 1
                    case "done":
                        timings = {**data["timingsMs"], "clientFirstDelta": first, "clientTotal": received}
                    case "error":
                        raise RuntimeError(data["message"])
    if timings is None or first is None or recall != 8 or rerank != 8:
        raise RuntimeError("Missing stage, expected Top-8 candidates and a completed stream")
    return {
        "question": question,
        "answer_characters": characters,
        "delta_events": events,
        "timings_ms": timings,
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--url", default="http://127.0.0.1:8092")
    parser.add_argument("--samples", type=int, default=12)
    parser.add_argument("--warmup", type=int, default=2)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    if args.samples < 2 or args.warmup < 0:
        parser.error("at least two samples and a non-negative warm-up count are required")
    root = args.url.rstrip("/")
    with urlopen(root + "/api/config", timeout=10) as response:
        config = json.load(response)
    if config["mode"] != "live" or config["chunks"] < 8:
        raise RuntimeError("Start the live-mode service with an initialized index")
    for i in range(args.warmup):
        request(root, QUESTIONS[i % len(QUESTIONS)])
    runs = []
    for i in range(args.samples):
        result = request(root, QUESTIONS[i % len(QUESTIONS)])
        runs.append(result)
        timings = result["timings_ms"]
        print(f"Live {i + 1}/{args.samples} recall={timings['recall']:.2f} ms "
              f"first={timings['clientFirstDelta']:.0f} ms total={timings['clientTotal']:.0f} ms", flush=True)
    summary = {}
    for name in runs[0]["timings_ms"]:
        samples = [run["timings_ms"][name] for run in runs]
        summary[name] = {
            "p50": statistics.median(samples),
            "p95": statistics.quantiles(samples, n=100, method="inclusive")[94],
            "min": min(samples),
            "max": max(samples),
        }
    args.output.write_text(json.dumps({
        "config": config, "warmup": args.warmup, "summary_ms": summary, "runs": runs,
    }, indent=2, ensure_ascii=False) + "\n")


if __name__ == "__main__":
    main()
