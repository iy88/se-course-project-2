"""Generate one shared vector snapshot for the isolated short-text benchmark."""
import argparse
from concurrent.futures import ThreadPoolExecutor
import hashlib
import json
from pathlib import Path
import time

import psycopg

from hybrid_cloud import MODEL, client
from recall import make_short_documents


def source_records(path):
    lines = path.read_text().strip().split('\n## ')
    title = lines[0].splitlines()[0].removeprefix('# ')
    for ordinal, paragraph in enumerate(lines[1:], 1):
        section, body = paragraph.split('\n', 1)
        yield f'{path.name}#{ordinal}', title, section, body.strip()


def seed(args, model):
    docs = args.directory / 'docs'
    docs.mkdir(exist_ok=True)
    files = sorted(docs.glob('benchmark-*.md'))
    if len(files) != 1000:
        files = make_short_documents(docs, 1000)
    records = [row for file in files for row in source_records(file)]
    assert len(records) == 256_000
    directory_records = {(row[1] + '.md', row[2].split()[-1]): row[3] for row in records}
    cases = json.loads(args.queries.read_text())
    for case in cases['runs'] + cases['warmup']:
        expected = case['expected']
        body = directory_records[expected['file'], expected['marker']]
        assert f'{expected["minutes"]} 分钟' in body and f'{expected["retention_days"]} 天' in body
    del directory_records
    values = dict(line.split('=', 1) for line in args.env.read_text().splitlines()
                  if '=' in line and not line.lstrip().startswith('#'))
    workspace = values['DASHSCOPE_WORKSPACE_ID'].strip()
    region = values.get('DASHSCOPE_REGION', 'cn-beijing').strip()
    model_identity = f'https://{workspace}.{region}.maas.aliyuncs.com/api/v1|{model}'
    digest = hashlib.sha256((model_identity + '\0' + '1024').encode())
    for identifier, title, section, body in records:
        digest.update(f'\0{identifier}\0{title} / {section}\n{body}'.encode())
    generation = digest.hexdigest()
    call = client(args.env)

    def vectorize(batch):
        texts = [f'{title} / {section}\n{body}' for _, title, section, body in batch]
        response = call('/api/v1/services/embeddings/text-embedding/text-embedding',
                        {'model': model, 'input': {'texts': texts},
                         'parameters': {'text_type': 'document', 'dimension': 1024}})
        vectors = sorted(response['embeddings'], key=lambda row: row.get('index', row.get('text_index')))
        assert len(vectors) == len(batch)
        return [(generation, *row, model_identity, json.dumps(embedding['embedding'], separators=(',', ':')))
                for row, embedding in zip(batch, vectors, strict=True)]

    sql = """CREATE TABLE IF NOT EXISTS rag_mvp_chunks (
        generation text NOT NULL, chunk_id text NOT NULL, source_title text NOT NULL,
        section_title text NOT NULL, body text NOT NULL, embedding_model text NOT NULL,
        embedding {} NOT NULL, PRIMARY KEY (generation, chunk_id))"""
    with (psycopg.connect(args.old, autocommit=True) as old,
          psycopg.connect(args.new, autocommit=True) as new,
          ThreadPoolExecutor(max_workers=args.workers) as workers):
        old.execute('CREATE EXTENSION IF NOT EXISTS vector')
        new.execute('CREATE EXTENSION IF NOT EXISTS vector')
        old.execute(sql.format('vector(1024)'))
        new.execute(sql.format('vector(1024)'))
        counts = [db.execute('SELECT count(*) FROM rag_mvp_chunks WHERE generation=%s',
                             (generation,)).fetchone()[0] for db in (old, new)]
        if counts[0] != counts[1]:
            raise RuntimeError(f'Unequal partial input snapshots: {counts}')
        for offset in range(counts[0], len(records), 2000):
            group = records[offset:offset+2000]
            pending = [group[i:i+20] for i in range(0, len(group), 20)]
            embedded = [row for batch in workers.map(vectorize, pending) for row in batch]
            for db in (old, new):
                with db.cursor().copy('COPY rag_mvp_chunks FROM STDIN') as writer:
                    for row in embedded:
                        writer.write_row(row)
            print(f'Local vectors loaded: {offset+len(group)}/{len(records)}', flush=True)
        old.execute('ANALYZE rag_mvp_chunks')
        new.execute('ANALYZE rag_mvp_chunks')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--directory', type=Path, required=True)
    parser.add_argument('--queries', type=Path, required=True)
    parser.add_argument('--env', type=Path, required=True)
    parser.add_argument('--old', required=True)
    parser.add_argument('--new', required=True)
    parser.add_argument('--workers', type=int, default=12)
    parser.add_argument('--model', default=MODEL)
    args = parser.parse_args()
    seed(args, args.model)
