#!/usr/bin/env python3
"""Run isolated PostgreSQL GIN and Lucene BM25 benchmarks on the saved short corpus.

Usage: python3 recall_lexical.py DOCUMENT_DIR JAVA_CLASSPATH OUTPUT_TSV [all-terms|drop-common]
Use - for DOCUMENT_DIR to regenerate the corpus with recall.py (requires numpy and psycopg).
Classpath contains Lucene core, analysis-common and SmartCN 9.12.3 and PostgreSQL JDBC 42.7.8.
"""
import json
import os
from pathlib import Path
import re
import secrets
import socket
import subprocess
import sys
import tempfile

HERE = Path(__file__).resolve().parent
TOPICS = ("GPU预约", "课程教室", "答辩评分", "资料审核", "图书借阅", "实验报告", "软件测试", "机房门禁")


def main():
    documents, classpath, output = sys.argv[1:4]
    policy = sys.argv[4] if len(sys.argv) > 4 else "all-terms"
    if policy not in ("all-terms", "drop-common"):
        raise ValueError(f"Unknown query policy: {policy}")
    cases = json.loads((HERE / "recall-bailian-knowledge-short-1000-2026-12-03.json").read_text())
    with tempfile.TemporaryDirectory(prefix="p2lex-", dir="/tmp") as scratch:
        root = Path(scratch)
        if documents == "-":
            from recall import make_short_documents

            generated = root / "documents"
            generated.mkdir()
            paths = make_short_documents(generated, 1000)
        else:
            paths = sorted(Path(documents).glob("benchmark-*.md"))
        assert len(paths) == 1000
        records = {}
        with (root / "chunks.tsv").open("w") as chunks:
            for path in paths:
                sections = re.findall(r"^## 临时记录 (\S+)\n\n([^\n]+)", path.read_text(), re.M)
                assert len(sections) == 256
                for marker, body in sections:
                    key = len(records) + 1
                    records[marker] = (key, path.name, body)
                    print(f"{key}\t临时记录 {marker} {body}", file=chunks)
        assert len(records) == 256000
        with (root / "queries.tsv").open("w") as queries:
            for group, samples in (("warmup", cases["warmup"]), ("id", cases["runs"])):
                for case in samples:
                    expected = case["expected"]
                    key, file, body = records[expected["marker"]]
                    assert file == expected["file"] and f'{expected["minutes"]} 分钟' in body
                    assert f'{expected["retention_days"]} 天' in body
                    print(group, key, case["query"], sep="\t", file=queries)
            for topic in TOPICS:
                for phrase in ("等待期为多少分钟", "归档保留多少天"):
                    print("broad", 0, f"{topic}{phrase}", sep="\t", file=queries)
        with socket.socket() as probe:
            probe.bind(("127.0.0.1", 0))
            port = probe.getsockname()[1]
        bin_dir = Path(subprocess.check_output(["pg_config", "--bindir"], text=True).strip())
        password = secrets.token_hex(24)
        password_file = root / "init-password"
        password_file.write_text(password + "\n")
        try:
            subprocess.run([bin_dir / "initdb", "-D", root / "pg", "--auth-local=trust",
                            "--auth-host=scram-sha-256", "--pwfile", password_file,
                            "--encoding=UTF8", "--locale=C"], check=True, stdout=subprocess.DEVNULL)
        finally:
            password_file.unlink()
        ctl = [bin_dir / "pg_ctl", "-D", root / "pg"]
        subprocess.run([*ctl, "-l", root / "pg.log", "-o", f"-h 127.0.0.1 -k {root} -p {port}",
                        "-w", "start"], check=True)
        try:
            subprocess.run(["java", "--enable-native-access=ALL-UNNAMED", "-Xmx2g", "-cp", classpath,
                            HERE / "RecallLexical.java", root, str(port), Path(output).resolve(), policy],
                           env={**os.environ, "LEXICAL_BENCHMARK_DB_PASSWORD": password}, check=True)
        finally:
            subprocess.run([*ctl, "-m", "fast", "-w", "stop"], check=True)


if __name__ == "__main__":
    main()
