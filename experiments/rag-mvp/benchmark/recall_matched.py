"""Compare local semantic recall with the saved hosted workload."""
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
import http.client
import json
import math
import random
import re
import statistics
import subprocess
import tempfile
import time
from urllib.request import Request, urlopen
from urllib.error import HTTPError

import psycopg

from recall import HEADING, make_short_documents

ROOT = Path(__file__).resolve().parents[1]
CLOUD = ROOT / 'benchmark/recall-bailian-knowledge-short-1000-2026-12-03.json'
MODEL = 'qwen3.7-text-embedding'
WIDTHS = (40, 100, 200, 400, 800)


def embedder():
    config = dict(line.split('=', 1) for line in (ROOT / '.env').read_text().splitlines()
                  if '=' in line and not line.lstrip().startswith('#'))
    workspace = config['DASHSCOPE_WORKSPACE_ID'].strip()
    region = config.get('DASHSCOPE_REGION', 'cn-beijing').strip()
    assert all(re.fullmatch('[a-zA-Z0-9-]+', value) for value in (workspace, region))
    url = (f'https://{workspace}.{region}.maas.aliyuncs.com/api/v1/'
           'services/embeddings/text-embedding/text-embedding')
    headers = {'Authorization': 'Bearer ' + config['DASHSCOPE_API_KEY'].strip(),
               'Content-Type': 'application/json'}

    def embed(texts, kind):
        data = json.dumps({'model': MODEL, 'input': {'texts': texts},
                           'parameters': {'text_type': kind, 'dimension': 1024}}).encode()
        for attempt in range(7):
            try:
                with urlopen(Request(url, data=data, headers=headers), timeout=40) as res:
                    obj = json.load(res)
                rows = sorted(obj['output']['embeddings'],
                              key=lambda x: x.get('index', x.get('text_index')))
                assert [x.get('index', x.get('text_index')) for x in rows] == list(range(len(texts)))
                return ['[' + ','.join(map(str, row['embedding'])) + ']' for row in rows], obj['usage']['total_tokens']
            except HTTPError as exc:
                if exc.code < 500 and exc.code != 429:
                    raise RuntimeError(f'Embedding HTTP {exc.code}') from None
            except (OSError, ValueError, http.client.HTTPException):
                pass
            time.sleep(min(2 ** attempt, 20) + random.random())
        raise RuntimeError('Embedding failed after retries')

    return embed


def records(files):
    for path in files:
        raw = path.read_bytes()
        headings = list(HEADING.finditer(raw))
        for i, heading in enumerate(headings):
            end = headings[i+1].start() if i+1 < len(headings) else len(raw)
            yield path.name, heading[1].decode().split()[-1], raw[heading.end():end].strip().decode()


def benchmark(conn, docs, cases, warmup, embed, output):
    conn.execute('CREATE EXTENSION vector')
    conn.execute('CREATE TABLE chunks (file text, marker text, body text, embedding vector(1024))')
    tokens = 0
    start = time.monotonic()
    for offset in range(0, len(docs), 2000):
        group = docs[offset:offset+2000]
        batches = [group[i:i+20] for i in range(0, len(group), 20)]
        with ThreadPoolExecutor(max_workers=12) as pool:
            for batch, (vectors, used) in zip(
                    batches, pool.map(lambda b: embed([f'临时记录 {m}\n{t}' for _, m, t in b], 'document'), batches),
                    strict=True):
                with conn.cursor().copy('COPY chunks FROM STDIN') as copy:
                    for row, vec in zip(batch, vectors, strict=True):
                        copy.write_row((*row, vec))
                tokens += used
        if (offset + len(group)) % 10000 == 0 or offset + len(group) == len(docs):
            print(f'Indexed input {offset+len(group):,}/{len(docs):,} | {tokens:,} tokens', flush=True)
    assert conn.execute('SELECT count(*) FROM chunks').fetchone()[0] == 256000
    conn.execute('ANALYZE chunks')
    ingest_s = time.monotonic() - start
    results = {}
    plans = {}
    base = 'SELECT file,marker,body FROM chunks ORDER BY embedding <=> %s::vector'
    for width in (None, *WIDTHS):
        name = 'exact' if width is None else f'hnsw_{width}'
        sql = base + (', marker' if width is None else '') + ' LIMIT 8'
        if width == WIDTHS[0]:
            conn.execute("SET maintenance_work_mem='3GB'")
            conn.execute('SET max_parallel_maintenance_workers=4')
            conn.execute('CREATE INDEX chunks_hnsw ON chunks USING hnsw (embedding vector_cosine_ops)')
            conn.execute('SET enable_seqscan=off')
            conn.execute('SET enable_sort=off')
        if width is not None:
            conn.execute(f'SET hnsw.ef_search={width}')
        rows = []
        for i, case in enumerate(warmup + cases):
            started = time.perf_counter()
            vectors, _ = embed([case['query']], 'query')
            hits = conn.execute(sql, (vectors[0],)).fetchall()
            ms = (time.perf_counter() - started) * 1000
            if i == 0:
                plan = '\n'.join(r[0] for r in conn.execute('EXPLAIN ' + sql, (vectors[0],)))
                assert ('using chunks_hnsw' in plan.lower()) == (width is not None)
                plans[name] = re.sub(r"'\[[^']+\]'::vector", "'[query vector]'::vector", plan)
            if i < len(warmup):
                continue
            expected = case['expected']
            ranks = [k for k, (file, marker, body) in enumerate(hits, 1)
                     if (file, marker) == (expected['file'], expected['marker'])
                     and f"{expected['minutes']} 分钟" in body
                     and f"{expected['retention_days']} 天" in body]
            rows.append({'query': case['query'], 'mode': case['mode'], 'expected': expected,
                         'ms': ms, 'evidence_ranks': ranks, 'hits': hits})
        values = sorted(row['ms'] for row in rows)
        stats = {'p50_ms': statistics.median(values), 'p95_ms': values[math.ceil(.95*len(values))-1],
                 'evidence_at_8': sum(bool(row['evidence_ranks']) for row in rows),
                 'evidence_at_1': sum(1 in row['evidence_ranks'] for row in rows),
                 'by_form': {kind: {'n': sum(row['mode']==kind for row in rows),
                                    'hit_at_8': sum(row['mode']==kind and bool(row['evidence_ranks']) for row in rows)}
                             for kind in sorted({row['mode'] for row in rows})}}
        results[name] = {'summary': stats, 'runs': rows}
        output.write_text(json.dumps({'model': MODEL, 'source': CLOUD.name, 'documents': 1000,
                                      'chunks': len(docs), 'build_tokens': tokens, 'ingest_s': ingest_s,
                                      'warmup_per_method': len(warmup), 'plans': plans, 'results': results},
                                     ensure_ascii=False, indent=2) + '\n')
        print(name, stats, flush=True)


def main():
    cloud = json.loads(CLOUD.read_text())
    assert len(cloud['runs']) == 64
    output = ROOT / 'benchmark/recall-local-matched-short-1000-2026-12-03.json'
    bindir = Path(subprocess.check_output(['pg_config', '--bindir'], text=True).strip())
    with tempfile.TemporaryDirectory(prefix='p2matched-db-', dir='/tmp') as scratch:
        root = Path(scratch)
        docs_dir = root / 'docs'
        docs_dir.mkdir()
        docs = list(records(make_short_documents(docs_dir, 1000)))
        expected = {(f, m): b for f, m, b in docs}
        for case in cloud['runs'] + cloud['warmup']:
            e = case['expected']
            body = expected[e['file'], e['marker']]
            assert f"{e['minutes']} 分钟" in body and f"{e['retention_days']} 天" in body
        subprocess.run([bindir/'initdb', '-D', root/'pg', '--auth-local=trust', '--auth-host=reject',
                        '--encoding=UTF8', '--locale=C'], check=True, stdout=subprocess.DEVNULL)
        ctl = [bindir/'pg_ctl', '-D', root/'pg']
        subprocess.run([*ctl, '-l', root/'pg.log', '-o', f"-h '' -k {root} -p 55438", '-w', 'start'], check=True)
        try:
            with psycopg.connect(host=str(root), port=55438, dbname='postgres', autocommit=True) as conn:
                benchmark(conn, docs, cloud['runs'], cloud['warmup'], embedder(), output)
        finally:
            subprocess.run([*ctl, '-m', 'fast', '-w', 'stop'], check=True)


if __name__ == '__main__':
    main()
