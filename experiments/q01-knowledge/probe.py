"""Read-only probes for the Q-01 Bailian Knowledge experiment."""

import argparse
from datetime import datetime, timezone
from getpass import getpass
import json
import os
from pathlib import Path
import re
import sys
from urllib.error import HTTPError, URLError
from urllib.parse import urlencode
from urllib.request import Request, urlopen

MAIN_QUERY = "共享课件审核不通过后，应在几天内提交修订？"
CONTROL_QUERY = "独立归档的确认代号是什么？"
ROOT = Path(__file__).resolve().parent
MARKERS = {"Q01-REV-A17", "Q01-REV-B28", "Q01-REV-C39", "Q01-CONTROL-D40"}


def arguments():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=("retrieve", "search", "documents", "job", "files", "categories"))
    parser.add_argument("stage", help="Evidence label, e.g. KB-V01-baseline")
    parser.add_argument("--workspace", default=os.environ.get("BAILIAN_WORKSPACE_ID"))
    parser.add_argument("--index", default=os.environ.get("BAILIAN_INDEX_ID"))
    parser.add_argument("--service", default=os.environ.get("BAILIAN_SEARCH_SERVICE_ID"))
    parser.add_argument("--job")
    parser.add_argument("--category", help="Source category ID for files")
    parser.add_argument("--connector", help="Optional dataset ID for categories")
    parser.add_argument("--next-token", help="Next page token for files or categories")
    parser.add_argument("--top-k", type=int, default=5)
    parser.add_argument("--filters", type=Path, help="JSON search_filters array for retrieve")
    parser.add_argument("--query", default=MAIN_QUERY)
    parser.add_argument("--control", action="store_true")
    args = parser.parse_args()
    if not args.workspace or not re.fullmatch(r"[A-Za-z0-9-]+", args.workspace):
        parser.error("specify --workspace or BAILIAN_WORKSPACE_ID")
    if not re.fullmatch(r"[A-Za-z0-9_-]+", args.stage):
        parser.error("stage must consist of letters, digits, underscores or hyphens")
    if args.action in ("retrieve", "documents", "job") and not args.index:
        parser.error("specify --index or BAILIAN_INDEX_ID")
    if args.action == "search" and not args.service:
        parser.error("specify --service or BAILIAN_SEARCH_SERVICE_ID")
    if args.action == "files" and not args.category:
        parser.error("files requires --category")
    if args.action == "job" and not args.job:
        parser.error("job requires --job")
    if args.filters and args.action != "retrieve":
        parser.error("--filters is only supported by retrieve")
    if args.top_k < 1:
        parser.error("--top-k must be positive")
    return args


def build_request(args):
    query = CONTROL_QUERY if args.control else args.query
    if args.action == "retrieve":
        body = {"index_id": args.index, "query": query, "top_k": args.top_k}
        if args.filters:
            filters = json.loads(args.filters.read_text(encoding="utf-8"))
            if not isinstance(filters, list) or any(not isinstance(x, dict) for x in filters):
                raise ValueError("search_filters must be a JSON array of objects")
            body["search_filters"] = filters
        return "POST", "/api/v1/indices/rag/index/retrieve", body
    if args.action == "search":
        return "POST", "/api/v1/indices/knowledge/search", {
            "agent_id": args.service, "query": query
        }
    if args.action == "categories":
        body = {"type": "UNSTRUCTURED", "maxResult": 20}
        if args.connector:
            body["connectorId"] = args.connector
        if args.next_token:
            body["nextToken"] = args.next_token
        return "POST", "/api/v1/connector/dash/listCategory", body
    if args.action == "files":
        body = {"categoryId": args.category, "maxResult": 20}
        if args.next_token:
            body["nextToken"] = args.next_token
        return "POST", "/api/v1/connector/dash/listFile", body
    if args.action == "job":
        return "GET", "/api/v1/indices/rag/index_job/status", {
            "index_id": args.index, "job_id": args.job
        }
    return "GET", "/api/v1/indices/rag/index/files", {
        "index_id": args.index, "page_number": 1, "page_size": 20
    }


def main():
    args = arguments()
    try:
        method, path, params = build_request(args)
    except (OSError, ValueError) as error:
        sys.exit(str(error))

    key = os.environ.get("DASHSCOPE_API_KEY")
    if not key and sys.stdin.isatty():
        key = getpass("DashScope API Key（输入不回显）: ").strip()
    if not key:
        sys.exit("Set DASHSCOPE_API_KEY or run in a terminal to enter the key.")
    url = f"https://{args.workspace}.cn-beijing.maas.aliyuncs.com{path}"
    body = None
    if method == "GET":
        url += "?" + urlencode(params)
    else:
        body = json.dumps(params, ensure_ascii=False).encode("utf-8")
    request = Request(url, data=body, method=method, headers={
        "Authorization": f"Bearer {key}", "Content-Type": "application/json"
    })

    started = datetime.now(timezone.utc)
    try:
        with urlopen(request, timeout=30) as response:
            status, raw = response.status, response.read()
    except HTTPError as error:
        status, raw = error.code, error.read()
    except (URLError, TimeoutError) as error:
        status, raw = None, str(error).encode("utf-8")
    ended = datetime.now(timezone.utc)
    raw_text = raw.decode("utf-8", errors="replace").replace(key, "[redacted]")
    try:
        result = json.loads(raw_text)
    except ValueError:
        result = raw_text

    runs = ROOT / "runs"
    runs.mkdir(mode=0o700, exist_ok=True)
    output = runs / f"{started:%Y%m%dT%H%M%S.%fZ}-{args.stage}-{args.action}.json"
    evidence = {
        "stage": args.stage, "started_utc": started.isoformat(), "ended_utc": ended.isoformat(),
        "method": method, "path": path, "parameters": params,
        "http_status": status, "response": result,
    }
    descriptor = os.open(output, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    with os.fdopen(descriptor, "w", encoding="utf-8") as handle:
        json.dump(evidence, handle, ensure_ascii=False, indent=2)
        handle.write("\n")

    payload = result if isinstance(result, dict) else {}
    data = payload.get("data")
    nodes = data.get("nodes") if isinstance(data, dict) else None
    if nodes is None:
        nodes = payload.get("nodes")
    request_id = payload.get("request_id") or payload.get("requestId") or "-"
    print(f"HTTP {status} | request_id={request_id} | {output}")
    if isinstance(nodes, list):
        for rank, node in enumerate(nodes, 1):
            if not isinstance(node, dict):
                continue
            text = node.get("text", "")
            matched = sorted(mark for mark in MARKERS if mark in str(text))
            print(f"{rank:2}  {node.get('score', '-')}  {', '.join(matched) or '未含标记，核对 metadata'}")
    if args.action == "files" and isinstance(data, dict):
        for item in data.get("fileList") or []:
            print(f"{item.get('fileName', '-')}  {item.get('fileId', '-')}  {item.get('status', '-')}")
    if args.action == "categories" and isinstance(data, dict):
        for item in data.get("categoryList") or []:
            print(f"{item.get('categoryName', '-')}  {item.get('categoryId', '-')}")
    if args.action == "documents" and isinstance(data, dict):
        for item in data.get("rows") or []:
            print(f"{item.get('doc_name', '-')}  doc_id={item.get('doc_id', '-')}  categoryId={item.get('categoryId') or '-'}")
    if args.action in ("categories", "files") and isinstance(data, dict) and data.get("nextToken"):
        print(f"nextToken={data['nextToken']}")
    failed = (
        not status or not 200 <= status < 300
        or payload.get("status") == "FAILED" or payload.get("success") is False
        or (args.action in ("files", "categories") and payload.get("code") != "Success")
    )
    return int(failed)


if __name__ == "__main__":
    sys.exit(main())
