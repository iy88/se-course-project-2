"""Small paired PLAN/BM25/kNN/rerank probe on the repository's experiment fixtures."""
import argparse
from collections import defaultdict
import json
from pathlib import Path
import subprocess
import time
from urllib.parse import urlsplit
from urllib.request import Request, urlopen
from uuid import uuid4

from pilot import call, documents

CASES = [
    ("指代追问", [
        ("user", "我在看校园计算中心 GPU 实验指南。"),
        ("assistant", "我们可以按指南查看 GPU 实验机预约和容器结果保存。"),
    ], "那它一次最多能用几个小时？", ["gpu-lab:0"]),
    ("指代与复合题", [
        ("user", "我正在看 2026 年秋季的软件工程课程实验报告须知。"),
        ("assistant", "可以接着看实验报告的迟交规则和成绩复核流程。"),
    ], "那它能补交到多久、最高几分？如果对成绩有异议，多久内可以复核？",
        ["course-lab:0", "course-lab:2"]),
]
PLAN_MODEL = "qwen3.8-flash"
EMBEDDING_MODEL = "qwen3.7-text-embedding-flash"
RERANK_MODEL = "qwen3.7-text-rerank"
MAX_QUERIES = 4
CHANNEL_SIZE = 6
THRESHOLD = 0.60
SYSTEM = ("Identify the independent evidence sub-queries needed to answer the learner's question. "
          "Preserve course, term, campus and material qualifiers. Return strict JSON only: "
          '{"subqueries":[{"query":"text","facts":["short fact"]}]}. '
          f"Use at most {MAX_QUERIES} subqueries including the original question; "
          "never add facts that are not requested.")


def provider(config, payload):
    start = time.monotonic()
    response = subprocess.run(
        ["curl", "--config", str(config), "--silent", "--fail", "--max-time", "30",
         "--header", "Content-Type: application/json", "--data-binary", "@-"],
        input=json.dumps(payload, ensure_ascii=False), capture_output=True, text=True, check=False,
    )
    if response.returncode:
        raise RuntimeError(f"provider curl status {response.returncode}")
    data = json.loads(response.stdout)
    if not data.get("output"):
        code = data.get("code", "missing output")
        raise RuntimeError(f"provider returned no output ({code})")
    return data, round((time.monotonic() - start) * 1000)


def plan(config, history, question):
    messages = [{"role": role, "content": [{"text": text}]}
                for role, text in [("system", SYSTEM), *history, ("user", question)]]
    result, elapsed = provider(config, {
        "model": PLAN_MODEL, "input": {"messages": messages},
        "parameters": {"enable_thinking": False, "max_tokens": 256},
    })
    content = result["output"]["choices"][0]["message"]["content"]
    raw = "".join(part.get("text", "") for part in content)
    parsed = json.loads(raw)
    items = parsed["subqueries"]
    if set(parsed) != {"subqueries"} or not 1 <= len(items) <= MAX_QUERIES:
        raise ValueError("PLAN output violates the bounded subquery schema")
    ordered = {question: []}
    for item in items:
        query = item["query"].strip()
        facts = item.get("facts", [])
        if not query or len(query) > 2000 or len(facts) > 8 or any(
            not isinstance(fact, str) or not 0 < len(fact.strip()) <= 500 for fact in facts
        ):
            raise ValueError("PLAN output has invalid query or facts")
        if query == question:
            ordered[query] = facts
        elif len(ordered) < MAX_QUERIES:
            ordered.setdefault(query, facts)
    return raw, ordered, elapsed, result.get("usage")


def embeddings(config, texts, text_type):
    result, _ = provider(config, {"model": EMBEDDING_MODEL, "input": {"texts": texts},
        "parameters": {"text_type": text_type, "dimension": 1024}})
    indexed = [(row.get("index", row.get("text_index")), row["embedding"])
               for row in result["output"]["embeddings"]]
    if any(not isinstance(index, int) for index, _ in indexed):
        raise ValueError("provider omitted an embedding index")
    indexed.sort(key=lambda item: item[0])
    if [index for index, _ in indexed] != list(range(len(texts))):
        raise ValueError("provider omitted an embedding")
    return [vector for _, vector in indexed]


def es(endpoint, path, method="GET", payload=None):
    body = None if payload is None else (
        payload.encode() if isinstance(payload, str) else json.dumps(payload).encode()
    )
    kind = "application/x-ndjson" if isinstance(payload, str) else "application/json"
    request = Request(endpoint + path, data=body, method=method, headers={"Content-Type": kind})
    with urlopen(request, timeout=20) as response:
        return json.load(response)


def search(endpoint, index, query, vector):
    path = f"/{index}/_search"
    requests = {
        "bm25": {"query": {"match": {"text": query}}},
        "knn": {"knn": {"field": "vector", "query_vector": vector,
                       "k": CHANNEL_SIZE, "num_candidates": 20}},
    }
    return {channel: [hit["_id"] for hit in es(endpoint, path, "POST",
            {**payload, "_source": False, "size": CHANNEL_SIZE})["hits"]["hits"]]
            for channel, payload in requests.items()}


def select(ranked, sources, queries, corpus):
    picked = []
    used = 0

    def take(key):
        nonlocal used
        cost = len(corpus[key].encode())
        if key in picked or len(picked) >= 4 or used + cost > 4000:
            return False
        picked.append(key)
        used += cost
        return True

    for query, facts in queries.items():
        for key in ranked:
            if (query in sources[key] or any(fact.lower() in corpus[key].lower() for fact in facts)) and take(key):
                break
    for key in ranked:
        take(key)
    return picked


def run_mode(args, index, corpus, question, queries, rewrite):
    vectors = embeddings(args.embedding_config, list(queries), "query")
    scores = defaultdict(float)
    sources = defaultdict(set)
    channels = {}
    for query, vector in zip(queries, vectors, strict=True):
        channels[query] = search(args.es, index, query, vector)
        for keys in channels[query].values():
            for rank, key in enumerate(keys, 1):
                scores[key] += 1 / (60 + rank)
                sources[key].add(query)
    candidates = sorted(scores, key=lambda key: (-scores[key], key))
    resolved = "\n".join(query for query in queries if query != question)
    rerank_query = resolved[:2000] if rewrite and resolved else question
    result = call(args.rerank_config, RERANK_MODEL, rerank_query, [corpus[key] for key in candidates])
    rerank_scores = {key: result["scores"][str(i)] for i, key in enumerate(candidates)}
    ranked = sorted((key for key, score in rerank_scores.items() if score >= THRESHOLD),
                    key=rerank_scores.get, reverse=True)
    return {"queries": list(queries), "channels": channels, "candidates": candidates,
            "rerank_query": rerank_query, "rerank_ms": result["elapsedMs"],
            "selected": select(ranked, sources, queries if rewrite else {}, corpus),
            "rerank_scores": rerank_scores}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("plan", "embedding", "rerank"):
        parser.add_argument(f"--{name}-config", type=Path, required=True)
    parser.add_argument("--es", default="http://127.0.0.1:59224")
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    endpoint = urlsplit(args.es)
    if endpoint.hostname != "127.0.0.1" or endpoint.scheme != "http" or endpoint.path:
        parser.error("--es must identify a dedicated loopback instance")
    corpus = dict(documents())
    vectors = embeddings(args.embedding_config, list(corpus.values()), "document")
    index = "qa-plan-review-" + uuid4().hex
    es(args.es, f"/{index}", "PUT", {"mappings": {"properties": {
        "text": {"type": "text", "analyzer": "cjk"},
        "vector": {"type": "dense_vector", "dims": 1024, "index": True, "similarity": "cosine"},
    }}})
    output = []
    try:
        bulk = "\n".join(item for (key, text), vector in zip(corpus.items(), vectors, strict=True)
                         for item in (json.dumps({"index": {"_id": key}}),
                                      json.dumps({"text": text, "vector": vector}))) + "\n"
        if es(args.es, f"/{index}/_bulk?refresh=true", "POST", bulk)["errors"]:
            raise RuntimeError("fixture indexing failed")
        for label, history, question, expected in CASES:
            raw, queries, elapsed, usage = plan(args.plan_config, history, question)
            off = run_mode(args, index, corpus, question, {question: []}, False)
            on = run_mode(args, index, corpus, question, queries, True)
            for row in (off, on):
                row["covered"] = sorted(set(row["selected"]).intersection(expected))
            output.append({"case": label, "question": question, "expected": expected,
                           "plan": raw, "plan_ms": elapsed, "plan_usage": usage, "off": off, "on": on})
    finally:
        es(args.es, f"/{index}", "DELETE")
    args.output.write_text(json.dumps(output, ensure_ascii=False, indent=2) + "\n")
    for result in output:
        for mode in ("off", "on"):
            row = result[mode]
            print(result["case"], mode, json.dumps({key: row[key] for key in (
                "queries", "rerank_query", "selected", "covered")}, ensure_ascii=False))


if __name__ == "__main__":
    main()
