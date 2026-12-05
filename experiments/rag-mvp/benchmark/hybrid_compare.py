"""Run matching hybrid-recall requests and evaluate exact source evidence."""
import argparse
import json
from pathlib import Path
import re
import statistics
import time
from urllib.request import Request, urlopen

from hybrid_cloud import RAG, client


def local(url, query):
    body = json.dumps({'prompt': query}).encode()
    request = Request(url.rstrip('/') + '/api/recall', body, {'Content-Type': 'application/json'})
    with urlopen(request, timeout=90) as response:
        data = json.load(response)
    hits = [(item['fileName'], item['section'] + '\n' + item['text']) for item in data['hits']]
    return hits, {key: data[key] for key in ('embeddingMs', 'retrievalMs', 'recallMs')}


def hosted(call, index, query):
    data = call(RAG + 'index/retrieve', {'index_id': index, 'query': query,
        'top_k': 8, 'enable_rewrite': False, 'enable_reranking': False,
        'dense_similarity_top_k': 8, 'sparse_similarity_top_k': 8})
    hits = []
    for node in data['nodes']:
        metadata = node.get('metadata') or {}
        filename = str(metadata.get('doc_name') or metadata.get('file_name') or node.get('title') or '')
        filename = re.search(r'benchmark-\d{4}', filename)
        hits.append((filename.group() + '.md' if filename else '',
                     str(metadata.get('hier_title') or '') + '\n' + node.get('text', '')))
    return hits, {'downgraded': data.get('isDowngrade', False)}


def summarize(runs):
    latencies = [row['client_ms'] for row in runs]
    ranks = [row['rank'] for row in runs]
    return {'n': len(runs), 'p50_ms': statistics.median(latencies),
            'p95_ms': statistics.quantiles(latencies, n=100, method='inclusive')[94],
            'hit_at_1': sum(rank == 1 for rank in ranks), 'hit_at_8': sum(rank is not None for rank in ranks),
            'full_top_8': sum(len(row['hits']) == 8 for row in runs),
            'downgraded': sum(bool(row.get('downgraded')) for row in runs),
            'mrr_at_8': sum(1/rank for rank in ranks if rank) / len(ranks),
            'groups': {form: {'n': sum(row['mode'] == form for row in runs),
                              'hit_at_8': sum(row['mode'] == form and row['rank'] is not None for row in runs)}
                       for form in sorted({row['mode'] for row in runs})}}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--queries', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--old')
    parser.add_argument('--new')
    parser.add_argument('--env', type=Path)
    parser.add_argument('--cloud-state', type=Path)
    args = parser.parse_args()
    modes = {}
    for name, endpoint in [('lucene_pgvector', args.old), ('elasticsearch', args.new)]:
        if endpoint:
            with urlopen(endpoint + '/api/config', timeout=8) as response:
                config = json.load(response)
            assert config['chunks'] == 256000 and config['mode'] == 'live', config
            modes[name] = lambda query, url=endpoint: local(url, query)
    cloud_previous = float('-inf')
    if args.cloud_state:
        state = json.loads(args.cloud_state.read_text())
        assert state['ready'] and len(state['files']) == 1000
        call = client(args.env)

        modes['bailian'] = lambda query: hosted(call, state['index'], query)
    if not modes:
        parser.error('select at least one endpoint')
    cases = json.loads(args.queries.read_text())
    rows = {name: [] for name in modes}
    names = list(modes)
    for index, case in enumerate(cases['warmup'] + cases['runs']):
        for mode in names[index%len(names):] + names[:index%len(names)]:
            if mode == 'bailian':
                time.sleep(max(0, 1.15 - (time.monotonic() - cloud_previous)))
                cloud_previous = time.monotonic()
            started = time.monotonic()
            hits, measures = modes[mode](case['query'])
            elapsed = (time.monotonic() - started) * 1000
            hits = hits[:8]
            if mode != 'bailian':
                assert len(hits) == 8, (mode, len(hits))
            expected = case['expected']
            rank = next((rank for rank, (filename, text) in enumerate(hits, 1)
                         if filename == expected['file'] and expected['marker'] in text
                         and re.search(rf'(?<![0-9]){expected["minutes"]}\s*分钟', text)
                         and re.search(rf'(?<![0-9]){expected["retention_days"]}\s*天', text)), None)
            if index >= len(cases['warmup']):
                rows[mode].append({**case, 'rank': rank, 'client_ms': elapsed, **measures,
                                   'hits': hits})
        if (index+1)%8 == 0:
            print(f'completed query groups: {index+1}', flush=True)
    summary = {name: summarize(items) for name, items in rows.items()}
    args.output.write_text(json.dumps({'summary': summary, 'runs': rows}, ensure_ascii=False, indent=2) + '\n')
    print(json.dumps(summary, ensure_ascii=False), flush=True)


if __name__ == '__main__':
    main()
