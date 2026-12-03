#!/usr/bin/env python3
"""Benchmark the MVP's exact PostgreSQL recall and optionally compare HNSW."""

import argparse
import base64
from concurrent.futures import ThreadPoolExecutor
import json
from pathlib import Path
import random
import re
import statistics
import struct
import subprocess
import tempfile
import threading
import time

import numpy as np
import psycopg

DOCUMENT_BYTES = 1024 * 1024
SECTION_BYTES = 4 * 1024
SHORT_SECTIONS = 256
COURSE_TOPICS = ("GPU预约", "课程教室", "答辩评分", "资料审核", "图书借阅", "实验报告", "软件测试", "机房门禁")
DIMENSIONS = 1024
GENERATION = "a" * 64
MODEL_ID = "synthetic-normal-1024"
APP_SOURCE = (
    Path(__file__).resolve().parents[1]
    / "server/src/main/java/edu/project2/rag/CorpusIndex.java"
)
HEADING = re.compile(rb"^## (.+)$", re.MULTILINE)
COPY_HEADER = b"PGCOPY\n\xff\r\n\0" + struct.pack(">ii", 0, 0)
VECTOR_HEADER = struct.pack(">hh", DIMENSIONS, 0)


def elapsed_ms(start):
    return (time.perf_counter() - start) * 1000


def summary(values):
    return {
        "p50": statistics.median(values),
        "p95": statistics.quantiles(values, n=100, method="inclusive")[94],
        "min": min(values),
        "max": max(values),
    }


def load_sql():
    source = APP_SOURCE.read_text()
    ddl = re.search(r'"""\s*(CREATE TABLE IF NOT EXISTS rag_mvp_chunks\s*\(.*?)\s*"""', source, re.S)[1]
    query = re.search(r'"""\s*(SELECT chunk_id, source_title, section_title, body,.*?)\s*"""', source, re.S)[1]
    query = re.sub(r":(vector|generation|documentGeneration|limit)\b", r"%(\1)s", query)
    return ddl, query


def make_documents(directory, count):
    random_bytes = random.Random(20261203)
    files = []
    for number in range(1, count + 1):
        name = f"benchmark-{number:04}"
        file = directory / (name + ".md")
        remaining = DOCUMENT_BYTES
        with file.open("wb") as out:
            title = f"# {name}\n".encode()
            out.write(title)
            remaining -= len(title)
            ordinal = 1
            while remaining:
                head = f"\n## Section {ordinal:03}\n".encode()
                size = remaining if remaining < SECTION_BYTES + len(head) else SECTION_BYTES
                length = size - len(head)
                body = base64.b64encode(random_bytes.randbytes((length * 3 + 3) // 4))
                out.write(head + body[:length])
                remaining -= size
                ordinal += 1
        if file.stat().st_size != DOCUMENT_BYTES:
            raise RuntimeError(f"Incorrect file size: {file.name}")
        files.append(file)
    return files


def make_short_documents(directory, count):
    rng = random.Random(20261203)
    files = []
    for number in range(1, count + 1):
        name = f"benchmark-{number:04}"
        file = directory / (name + ".md")
        with file.open("w", encoding="utf-8", newline="\n") as out:
            out.write(f"# {name}\n")
            for section in range(1, SHORT_SECTIONS + 1):
                topic = COURSE_TOPICS[(number + section) % len(COURSE_TOPICS)]
                minutes = rng.randrange(15, 501)
                days = rng.randrange(1, 121)
                out.write(f"\n## 临时记录 KB-{number:04d}-{section:03d}\n\n"
                          f"{topic}的等待期为 {minutes} 分钟，归档保留 {days} 天。\n")
        files.append(file)
    return files


def encode_field(value):
    return struct.pack(">i", len(value)) + value


def load_chunks(conn, files):
    vectors = np.random.default_rng(20261203)
    count = 0
    text_bytes = 0
    generation = encode_field(GENERATION.encode())
    model_id = encode_field(MODEL_ID.encode())
    with conn.cursor().copy("COPY rag_mvp_chunks FROM STDIN (FORMAT BINARY)") as copy:
        copy.write(COPY_HEADER)
        for file in files:
            contents = file.read_bytes()
            headings = list(HEADING.finditer(contents))
            title = encode_field(contents.splitlines()[0][2:])
            embeddings = vectors.standard_normal((len(headings), DIMENSIONS), dtype=np.float32).astype(">f4")
            block = bytearray()
            for index, heading in enumerate(headings):
                end = headings[index + 1].start() if index + 1 < len(headings) else len(contents)
                body = contents[heading.end():end].strip()
                block.extend(struct.pack(">h", 7))
                block.extend(generation)
                block.extend(encode_field(f"{file.name}#{index + 1}".encode()))
                block.extend(title)
                block.extend(encode_field(heading[1]))
                block.extend(encode_field(body))
                block.extend(model_id)
                block.extend(encode_field(VECTOR_HEADER + embeddings[index].tobytes()))
                count += 1
                text_bytes += len(body)
            copy.write(block)
        copy.write(struct.pack(">h", -1))
    return count, text_bytes


def params(vector, limit):
    return {"vector": vector, "generation": GENERATION, "documentGeneration": "test-uploads", "limit": limit}


def execute(conn, query, vector, limit):
    return conn.execute(query, params(vector, limit)).fetchall()


def measure(connect, query, queries, concurrency, samples, limit):
    gate = threading.Barrier(concurrency + 1, timeout=30)

    def worker(worker_id):
        results = []
        with connect() as conn:
            gate.wait()
            for i in range(worker_id, samples, concurrency):
                start = time.perf_counter()
                query_id = i % len(queries)
                rows = execute(conn, query, queries[query_id], limit)
                latency = elapsed_ms(start)
                if len(rows) != limit or any(not row[3] for row in rows):
                    raise RuntimeError("Incomplete recall result")
                results.append((query_id, latency, [row[0] for row in rows]))
        return results

    with ThreadPoolExecutor(max_workers=concurrency) as pool:
        futures = [pool.submit(worker, worker_id) for worker_id in range(concurrency)]
        started = time.perf_counter()
        gate.wait()
        results = [result for future in futures for result in future.result()]
        seconds = time.perf_counter() - started
    values = [latency for _, latency, _ in results]
    return {
        "concurrency": concurrency,
        "samples": len(values),
        "latency_ms": summary(values),
        "qps": len(values) / seconds,
        "wall_s": seconds,
        "samples_ms": values,
    }, results


def log(message):
    print(message, flush=True)


def measure_exact(connect, query, queries, args, exact_ids, label):
    with connect() as conn:
        for vector in queries[:args.warmup]:
            if len(execute(conn, query, vector, args.top_k)) != args.top_k:
                raise RuntimeError("Warm-up did not return Top-K rows")
        explain = conn.execute("EXPLAIN (ANALYZE, BUFFERS, FORMAT JSON) " + query,
                               params(queries[0], args.top_k)).fetchone()[0][0]

    runs = []
    for concurrency in args.concurrency:
        run, results = measure(connect, query, queries, concurrency, args.samples, args.top_k)
        runs.append(run)
        for query_id, _, ids in results:
            if exact_ids.setdefault(query_id, ids) != ids:
                raise RuntimeError(f"Exact Top-K changed for query {query_id}")
        log(f"{label} sessions={concurrency} n={run['samples']} p50={run['latency_ms']['p50']:.1f} ms "
            f"p95={run['latency_ms']['p95']:.1f} ms throughput={run['qps']:.2f} queries/s")
    return {"explain": explain, "runs": runs}


def compare_parallel_workers(connect, query, queries, args):
    # The table hint lets PostgreSQL consider all tested widths on this table size.
    with connect() as conn:
        conn.execute(f"ALTER TABLE rag_mvp_chunks SET (parallel_workers={max(args.parallel_workers)})")

    comparisons = []
    exact_ids = {}
    for workers in args.parallel_workers:
        def configured_connect():
            conn = connect()
            conn.execute(f"SET max_parallel_workers_per_gather = {workers}")
            return conn

        result = measure_exact(configured_connect, query, queries, args, exact_ids, f"Exact workers={workers}")
        comparisons.append({"max_workers_per_query": workers, **result})
    return {"comparisons": comparisons, "verified_queries": len(exact_ids), "top_k_identical": True}


def uses_index(plan, index_name):
    return plan.get("Index Name") == index_name or any(
        uses_index(child, index_name) for child in plan.get("Plans", [])
    )


def compare_hnsw(connect, exact_query, queries, exact_ids, args):
    # The approximate index provides ordering by distance. The exact baseline keeps its ID tiebreaker.
    query, replacements = re.subn(r", chunk_id(?=\s+LIMIT)", "", exact_query)
    if replacements != 1:
        raise RuntimeError("Could not isolate distance ordering for HNSW")
    index_name = "rag_mvp_chunks_embedding_hnsw"
    with connect() as conn:
        conn.execute("SET statement_timeout = '20min'")
        conn.execute("SET maintenance_work_mem = '3GB'")
        conn.execute("SET max_parallel_maintenance_workers = 4")
        log("Building HNSW cosine index (m=16, ef_construction=64)…")
        started = time.perf_counter()
        conn.execute(f"CREATE INDEX {index_name} ON rag_mvp_chunks USING hnsw "
                     "(embedding vector_cosine_ops) WITH (m=16, ef_construction=64)")
        build_ms = elapsed_ms(started)
        index_bytes = conn.execute("SELECT pg_relation_size(%s)", (index_name,)).fetchone()[0]
        log(f"Built HNSW in {build_ms / 1000:.1f} s; index bytes={index_bytes}")

    comparisons = []
    for ef_search in args.hnsw_ef_search:
        planner_settings = []

        def indexed_connect():
            conn = connect()
            conn.execute(f"SET hnsw.ef_search = {ef_search}")
            for setting in planner_settings:
                conn.execute(setting)
            return conn

        with indexed_connect() as conn:
            explain_sql = "EXPLAIN (FORMAT JSON) " + query
            query_params = params(queries[0], args.top_k)
            automatic_plan = conn.execute(explain_sql, query_params).fetchone()[0][0]["Plan"]
            plan = automatic_plan
            for setting in ("SET enable_seqscan = off", "SET enable_sort = off"):
                if uses_index(plan, index_name):
                    break
                planner_settings.append(setting)
                conn.execute(setting)
                plan = conn.execute(explain_sql, query_params).fetchone()[0][0]["Plan"]
            if not uses_index(plan, index_name):
                log(f"Skipping ef_search={ef_search}: planner did not use HNSW")
                comparisons.append({"ef_search": ef_search, "status": "index_not_used"})
                continue
            if planner_settings:
                log(f"HNSW ef_search={ef_search}: planner needed {', '.join(planner_settings)}")
            for vector in queries[:args.warmup]:
                if len(execute(conn, query, vector, args.top_k)) != args.top_k:
                    raise RuntimeError("HNSW warm-up did not return Top-K rows")
            explain = conn.execute("EXPLAIN (ANALYZE, BUFFERS, FORMAT JSON) " + query,
                                   params(queries[0], args.top_k)).fetchone()[0][0]
            if not uses_index(explain["Plan"], index_name):
                raise RuntimeError(f"Planner did not use HNSW at ef_search={ef_search}")
        runs = []
        overlaps = {}
        for concurrency in args.concurrency:
            run, results = measure(indexed_connect, query, queries, concurrency, args.samples, args.top_k)
            runs.append(run)
            for query_id, _, ids in results:
                overlap = len(exact_ids[query_id].intersection(ids))
                if overlaps.setdefault(query_id, overlap) != overlap:
                    raise RuntimeError("Recall changed between searches of the same query")
            log(f"HNSW ef_search={ef_search} sessions={concurrency} n={run['samples']} "
                f"p95={run['latency_ms']['p95']:.2f} ms throughput={run['qps']:.2f} queries/s")
        comparisons.append({
            "ef_search": ef_search,
            "planner_settings": planner_settings,
            "mean_recall_at_k": statistics.mean(overlaps.values()) / args.top_k,
            "queries_with_all_exact_neighbors": sum(count == args.top_k for count in overlaps.values()),
            "matched_neighbors_per_query": [overlaps[i] for i in range(len(queries))],
            "explain": explain,
            "runs": runs,
        })
    return {"m": 16, "ef_construction": 64, "index_build_ms": build_ms,
            "index_bytes": index_bytes, "comparisons": comparisons}


def benchmark(socket_path, files, args, prepared):
    def connect():
        return psycopg.connect(host=str(socket_path), port=55432, dbname="postgres", autocommit=True,
                               prepare_threshold=None, options="-c statement_timeout=120s")

    ddl, query = load_sql()
    with connect() as conn:
        conn.execute("CREATE EXTENSION vector")
        conn.execute(ddl)
        start = time.perf_counter()
        chunks, text_bytes = load_chunks(conn, files)
        load_ms = elapsed_ms(start)
        conn.execute("ANALYZE rag_mvp_chunks")
        conn.execute("CHECKPOINT")
        log(f"Loaded {chunks:,} chunks into PostgreSQL in {load_ms / 1000:.1f} s")
        if conn.execute("SELECT count(*) FROM rag_mvp_chunks").fetchone()[0] != chunks:
            raise RuntimeError("Row count did not match generated chunks")
        if args.corpus == "short" and chunks != len(files) * SHORT_SECTIONS:
            raise RuntimeError("Short corpus did not produce the expected number of sections")
        table_bytes = conn.execute("SELECT pg_total_relation_size('rag_mvp_chunks')").fetchone()[0]
        version = conn.execute("SHOW server_version").fetchone()[0]
        vector_version = conn.execute("SELECT extversion FROM pg_extension WHERE extname='vector'").fetchone()[0]
        settings = {name: conn.execute(f"SHOW {name}").fetchone()[0] for name in (
            "shared_buffers", "work_mem", "max_parallel_workers_per_gather", "jit",
        )}
        if args.parallel_workers is not None:
            settings.update({name: conn.execute(f"SHOW {name}").fetchone()[0] for name in (
                "max_parallel_workers", "max_worker_processes", "parallel_leader_participation",
            )})
        rng = np.random.default_rng(271828)
        queries = ["[" + ",".join(f"{value:.7g}" for value in row) + "]"
                   for row in rng.standard_normal((args.queries, DIMENSIONS), dtype=np.float32)]

    source_sizes = [file.stat().st_size for file in files]
    result = {
        "corpus": args.corpus,
        "documents": len(files),
        "bytes_per_document": DOCUMENT_BYTES if args.corpus == "random-1mib" else None,
        "source_bytes": sum(source_sizes),
        "document_size_bytes": {"mean": statistics.mean(source_sizes), "min": min(source_sizes),
                                "max": max(source_sizes)},
        "body_bytes": text_bytes,
        "bytes_per_section_target": SECTION_BYTES if args.corpus == "random-1mib" else None,
        "chunks": chunks,
        "dimensions": DIMENSIONS,
        "top_k": args.top_k,
        "queries": args.queries,
        "warmup": args.warmup,
        "file_generation_ms": prepared,
        "copy_ms": load_ms,
        "table_bytes": table_bytes,
        "postgres_version": version,
        "pgvector_version": vector_version,
        "postgres_settings": settings,
    }
    if args.parallel_workers is not None:
        result["parallel_exact"] = compare_parallel_workers(connect, query, queries, args)
    else:
        exact_ids = {}
        result.update(measure_exact(connect, query, queries, args, exact_ids, "Exact"))
        if args.hnsw_ef_search:
            neighbors = {query_id: set(ids) for query_id, ids in exact_ids.items()}
            result["hnsw"] = compare_hnsw(connect, query, queries, neighbors, args)
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--corpus", choices=("random-1mib", "short"), default="random-1mib")
    parser.add_argument("--documents", type=int, default=1000)
    parser.add_argument("--samples", type=int, default=24, help="successful samples per concurrency level")
    parser.add_argument("--concurrency", type=int, nargs="+", default=[1, 4, 8])
    parser.add_argument("--queries", type=int, default=24)
    parser.add_argument("--warmup", type=int, default=4)
    parser.add_argument("--top-k", type=int, default=8)
    comparison = parser.add_mutually_exclusive_group()
    comparison.add_argument("--hnsw-ef-search", type=int, nargs="+", help="also test these HNSW search widths")
    comparison.add_argument("--parallel-workers", type=int, nargs="+", help="compare exact-search worker limits")
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    if args.documents < 1 or args.samples < 2 or args.top_k < 1 or not 1 <= args.warmup <= args.queries:
        parser.error("invalid benchmark dimensions")
    if min(args.concurrency) < 1 or max(args.concurrency) > args.samples:
        parser.error("concurrency must be between 1 and the sample count")
    if args.hnsw_ef_search and (args.samples < args.queries or any(
            not args.top_k <= width <= 1000 for width in args.hnsw_ef_search)):
        parser.error("HNSW requires one sample per query or more and search widths between top-k and 1000")
    if args.parallel_workers is not None and (args.samples < args.queries or min(args.parallel_workers) < 0):
        parser.error("Parallel comparison requires one sample per query or more and nonnegative worker limits")

    bindir = Path(subprocess.check_output(["pg_config", "--bindir"], text=True).strip())
    with tempfile.TemporaryDirectory(prefix="p2rb-", dir="/tmp") as directory:
        root = Path(directory)
        documents = root / "documents"
        documents.mkdir()
        started = time.perf_counter()
        generate = make_short_documents if args.corpus == "short" else make_documents
        files = generate(documents, args.documents)
        prepared = elapsed_ms(started)
        log(f"Generated {len(files):,} Markdown files ({args.corpus}) in {prepared / 1000:.1f} s")
        datadir = root / "pg"
        subnet = root / "sock"
        subnet.mkdir()
        subprocess.run([bindir / "initdb", "-D", datadir, "--auth-local=trust", "--auth-host=reject",
                        "--encoding=UTF8", "--locale=C"], check=True, stdout=subprocess.DEVNULL)
        pg_ctl = [bindir / "pg_ctl", "-D", datadir, "-l", root / "postgres.log"]
        subprocess.run([*pg_ctl, "-o", f"-h '' -k {subnet} -p 55432", "-w", "start"], check=True)
        try:
            result = benchmark(subnet, files, args, prepared)
            args.output.write_text(json.dumps(result, indent=2) + "\n")
        finally:
            subprocess.run([*pg_ctl, "-m", "fast", "-w", "stop"], check=True)


if __name__ == "__main__":
    main()
