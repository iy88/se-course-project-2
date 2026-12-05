"""Create an isolated Bailian benchmark knowledge base from the exact corpus files."""
import argparse
import base64
from concurrent.futures import ThreadPoolExecutor
import hashlib
from http.client import HTTPException
import json
from pathlib import Path
import re
import time
from urllib.error import HTTPError
from urllib.parse import urlencode, urlparse
from urllib.request import Request, urlopen

CONNECTOR = '/api/v1/connector/dash/'
RAG = '/api/v1/indices/rag/'
MODEL = 'qwen3.7-text-embedding'


def client(env):
    values = dict(line.split('=', 1) for line in env.read_text().splitlines()
                  if '=' in line and not line.lstrip().startswith('#'))
    workspace = values['DASHSCOPE_WORKSPACE_ID'].strip()
    region = values.get('DASHSCOPE_REGION', 'cn-beijing').strip()
    if not all(re.fullmatch('[a-zA-Z0-9-]+', value) for value in (workspace, region)):
        raise ValueError('Invalid workspace or region')
    origin = f'https://{workspace}.{region}.maas.aliyuncs.com'
    headers = {'Authorization': 'Bearer ' + values['DASHSCOPE_API_KEY'].strip(),
               'Content-Type': 'application/json'}

    def call(path, payload=None, query=None):
        url = origin + path + ('?' + urlencode(query) if query else '')
        data = None if payload is None else json.dumps(payload, ensure_ascii=False).encode()
        for attempt in range(6):
            try:
                with urlopen(Request(url, data, headers), timeout=45) as response:
                    result = json.load(response)
            except HTTPError as e:
                if e.code not in (429, 502, 503, 504):
                    raise RuntimeError(f'{path}: HTTP {e.code}') from None
                time.sleep(1.5 ** attempt)
                continue
            except (OSError, HTTPException, ValueError):
                time.sleep(1.5 ** attempt)
                continue
            if 'output' in result and result['output'] is not None:
                return result['output']
            status = result.get('status_code', result.get('status'))
            code = result.get('code')
            if status in (200, 'SUCCESS', 'Success') or code in ('Success', 'SUCCESS') or (
                    status is None and code is None and 'data' in result):
                return result.get('data')
            if status == 429 or 'throttl' in str(code).lower():
                time.sleep(1.5 ** attempt)
                continue
            raise RuntimeError(f'{path}: {status} {code}: {str(result.get("message", ""))[:200]}')
        raise RuntimeError(f'{path}: retry limit reached')

    return call


def provision(call, state_file, files, name):
    state = json.loads(state_file.read_text()) if state_file.exists() else {'files': {}}

    def save():
        state_file.write_text(json.dumps(state, indent=2))

    if 'category' not in state:
        category = call(CONNECTOR + 'addCategory', {'categoryName': name, 'categoryType': 'UNSTRUCTURED'})
        state['category'] = category['categoryId']
        save()
    category = state['category']

    def upload(file):
        data = file.read_bytes()
        lease = call(CONNECTOR + 'applyFileUploadLease', {
            'category': category, 'fileName': file.name, 'sizeBytes': str(len(data)),
            'contentMd5': base64.b64encode(hashlib.md5(data).digest()).decode()})
        params = lease.get('param', lease.get('uploadParam', {}))
        target = urlparse(params['url'])
        if target.scheme != 'https' or not target.hostname or not (
                target.hostname.endswith('.aliyuncs.com') or target.hostname.endswith('.aliyun.com')):
            raise RuntimeError('Unexpected object storage endpoint')
        for attempt in range(5):
            try:
                with urlopen(Request(params['url'], data, params['headers'], method='PUT'), timeout=30) as result:
                    result.read()
                break
            except HTTPError as e:
                if e.code not in (429, 502, 503, 504):
                    raise RuntimeError(f'File upload: HTTP {e.code}') from None
            except (OSError, HTTPException):
                pass
            time.sleep(1.5 ** attempt)
        else:
            raise RuntimeError(f'Object storage upload failed for {file.name}')
        registered = call(CONNECTOR + 'addFile', {'category': category, 'parser': 'AUTO_SELECT',
            'leaseId': lease.get('leaseId', lease.get('fileUploadLeaseId'))})
        return file.name, registered['fileId']

    pending = [file for file in files if file.name not in state['files']]
    with ThreadPoolExecutor(max_workers=5) as workers:
        for offset in range(0, len(pending), 5):
            start = time.monotonic()
            futures = [workers.submit(upload, f) for f in pending[offset:offset + 5]]
            errors = []
            for future in futures:
                try:
                    filename, file_id = future.result()
                    state['files'][filename] = file_id
                except Exception as error:
                    errors.append(error)
            save()
            if errors:
                raise errors[0]
            if len(state['files']) % 50 == 0:
                print(f'Cloud files registered: {len(state["files"])}/{len(files)}', flush=True)
            time.sleep(max(0, 1.05 - (time.monotonic() - start)))

    while 'index' not in state:
        token = None
        statuses = {}
        while True:
            data = call(CONNECTOR + 'listFile', {'categoryId': category, 'maxResult': 100,
                                                 **({'nextToken': token} if token else {})})
            rows = data.get('files', data.get('fileList', []))
            statuses.update((row['fileId'], row['status']) for row in rows)
            token = data.get('nextToken')
            if not token:
                break
        recorded = set(state['files'].values())
        failed = [value for key, value in statuses.items() if key in recorded and value in ('FAIL', 'PARSE_FAIL')]
        if failed:
            raise RuntimeError(f'{len(failed)} registered cloud files failed parsing')
        ready = sum(statuses.get(key) == 'PARSE_SUCCESS' for key in recorded)
        print(f'Cloud files parsed: {ready}/{len(files)}', flush=True)
        if ready == len(files):
            data = call(RAG + 'index/create_v2', {'name': name, 'structureType': 'unstructured',
                'sinkType': 'BUILT_IN', 'sourceType': 'DATA_CENTER_FILE', 'docIds': list(state['files'].values()),
                'dataSources': [{'sourceType': 'DATA_CENTER_FILE'}],
                'embeddingModelName': MODEL, 'chunkMode': 'h2', 'chunkSize': 500, 'overlapSize': 0,
                'enableRewrite': False, 'denseSimilarityTopK': 8, 'sparseSimilarityTopK': 8, 'rerankTopN': 8})
            state.update(index=data['pipelineId'], job=data['ingestionId'])
            save()
            break
        time.sleep(15)
    while True:
        data = call(RAG + 'index_job/status', query={'index_id': state['index'], 'job_id': state['job']})
        status = data.get('ingestion_status', data.get('status'))
        print(f'Cloud index status: {status}', flush=True)
        if status in ('COMPLETED', 'SUCCESS'):
            page = 1
            completed = set()
            while True:
                detail = call(RAG + 'index_job/status', query={'index_id': state['index'], 'job_id': state['job'],
                                                               'page_number': page, 'page_size': 100})
                rows = detail.get('rows', [])
                if not rows:
                    break
                failed = [row for row in rows if row.get('code') != 'FINISH']
                if failed:
                    raise RuntimeError(f'{len(failed)} documents did not finish indexing on page {page}')
                completed.update(row['doc_id'] for row in rows)
                if len(completed) >= detail.get('total_count', len(files)):
                    break
                page += 1
            if len(completed) != len(files):
                raise RuntimeError(f'Expected {len(files)} indexed documents, found {len(completed)}')
            state['ready'] = True
            save()
            return
        if status in ('FAILED', 'FAIL', 'CANCELED', 'CANCELLED'):
            raise RuntimeError(f'Cloud indexing finished with {status}')
        time.sleep(20)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--env', type=Path, required=True)
    parser.add_argument('--files', type=Path, required=True)
    parser.add_argument('--state', type=Path, required=True)
    parser.add_argument('--name', required=True)
    args = parser.parse_args()
    files = sorted(args.files.glob('benchmark-*.md'))
    if len(files) != 1000:
        parser.error('exactly 1000 benchmark Markdown files are required')
    provision(client(args.env), args.state, files, args.name)
