"""Opt-in, unprivileged local Nginx test. No system services or production listeners."""
from concurrent.futures import ThreadPoolExecutor
from contextlib import contextmanager, ExitStack
from http.client import HTTPConnection
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
import signal
import socket
import subprocess
import tempfile
import threading
import time
import unittest
from unittest.mock import patch

from test_release import CANDIDATE_NAME, OLD_NAME, DEPLOY, policy, release


@contextmanager
def origin():
    finish = threading.Event()
    bodies = []

    class Backend(BaseHTTPRequestHandler):
        def log_message(self, *args):
            pass

        def do_GET(self):
            self.send_response(200)
            self.send_header("Content-Type", "text/event-stream")
            self.end_headers()
            self.wfile.write(b"data: open\n\n")
            self.wfile.flush()
            finish.wait(25)
            self.wfile.write(b"data: done\n\n")

        def do_POST(self):
            bodies.append(self.rfile.read(int(self.headers["Content-Length"])))
            self.send_response(200)
            self.end_headers()
            self.wfile.write(b"received")

    with ThreadingHTTPServer(("127.0.0.1", 0), Backend) as server:
        thread = threading.Thread(target=server.serve_forever, daemon=True)
        thread.start()
        try:
            yield server.server_port, finish, bodies
        finally:
            finish.set()
            server.shutdown()
            thread.join()


def get(port, path):
    conn = HTTPConnection("127.0.0.1", port, timeout=2)
    try:
        conn.request("GET", path)
        response = conn.getresponse()
        return response.status, response.read()
    finally:
        conn.close()


@contextmanager
def nginx(shared_port=9):
    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp).resolve()
        with socket.socket() as sock:
            sock.bind(("127.0.0.1", 0))
            port = sock.getsockname()[1]
        config = root / "local.conf"

        templates = DEPLOY / "nginx"
        sites = (templates / "project2-sites.conf.example").read_text()
        sites = (sites.replace("listen 80;", f"listen 127.0.0.1:{port};")
                 .replace("/etc/nginx/project2/active.conf", str(root / "active.conf"))
                 .replace("/etc/nginx/project2/", str(templates) + "/"))

        def configure(upstream, version):
            if version in ("bootstrap", "maintenance"):
                route = (templates / "bootstrap.conf").read_text()
            else:
                name = OLD_NAME if version == "old" else CANDIDATE_NAME
                for app in ("user-web", "admin-web"):
                    folder = root / "releases" / name / app
                    folder.mkdir(parents=True, exist_ok=True)
                    (folder / "index.html").write_text(version + app)
                with patch.object(release, "ROOT", root):
                    route = release.nginx_route(name, {"api": (str(upstream),), "worker": (), "scheduler": ()})
            (root / "active.conf").write_text(route)
            config.write_text(f"""
daemon off;
worker_processes 1;
pid nginx.pid;
error_log error.log;
events {{ worker_connections 128; }}
http {{
    access_log off;
    client_body_temp_path body;
    proxy_temp_path proxy;
    fastcgi_temp_path fastcgi;
    uwsgi_temp_path uwsgi;
    scgi_temp_path scgi;
    server {{
        listen 127.0.0.1:{port};
        location = /other {{ proxy_pass http://127.0.0.1:{shared_port}; proxy_buffering off; }}
        location = /version {{ return 200 "{version}"; }}
        include "{DEPLOY}/nginx/project2-api-routes.conf";
    }}
    {sites}
}}
""")

        def ready(version):
            for _ in range(80):
                if proc.poll() is not None:
                    raise RuntimeError("Temporary Nginx failed to start")
                try:
                    if get(port, "/version") == (200, version.encode()):
                        return
                except OSError:
                    pass
                time.sleep(0.05)
            raise TimeoutError("Nginx did not switch")

        def switch(upstream, version):
            configure(upstream, version)
            before = release.nginx_workers()
            proc.send_signal(signal.SIGHUP)
            release.wait_for_handoff(before)
            ready(version)
            return before

        configure(9, "bootstrap")
        proc = subprocess.Popen(["nginx", "-e", str(root / "error.log"),
                                 "-p", str(root) + "/", "-c", str(config)], cwd=root)
        try:
            ready("bootstrap")
            with patch.object(release, "nginx_master", return_value=proc.pid):
                yield port, switch
        finally:
            proc.terminate()
            proc.wait(timeout=10)


class NginxTest(unittest.TestCase):
    def test_shared_stream_survives_both_sites_entering_and_leaving_maintenance(self):
        with origin() as other, nginx(other[0]) as (port, switch), ExitStack() as stack:
            def request(host, path, method="GET"):
                conn = HTTPConnection("127.0.0.1", port, timeout=3)
                try:
                    conn.request(method, path, headers={"Host": host, "X-Project2-Client-IP": release.SMOKE_IP})
                    response = conn.getresponse()
                    return response.status, response.headers, response.read()
                finally:
                    conn.close()

            sites = [("kejian.iy88.site", "/courses", "user-web"),
                     ("admin.kejian.iy88.site", "/accounts", "admin-web")]
            switch(9, "old")
            for host, path, app in sites:
                self.assertEqual(request(host, path)[2], ("old" + app).encode())
            stream = HTTPConnection("127.0.0.1", port, timeout=15)
            stack.callback(stream.close)
            stream.request("GET", "/other")
            events = stream.getresponse()
            self.assertEqual(events.readline(), b"data: open\n")
            before = switch(9, "maintenance")
            for host, path, _ in sites:
                for method, uri in (("GET", "/"), ("GET", path), ("GET", "/static/a.js"),
                                    ("GET", "/api/v1/account/session"), ("POST", "/api/v1/submit")):
                    with self.subTest(host=host, method=method, uri=uri):
                        code, headers, body = request(host, uri, method)
                        self.assertEqual(code, 503)
                        self.assertIn("课笺 · 系统维护中", body.decode())
                        self.assertIn("重新加载", body.decode())
                        self.assertNotIn(b"HTTP 503", body)
                        self.assertIn(policy.MAINTENANCE_MARKERS[1], body.decode())
                        self.assertEqual(headers.get_content_type(), "text/html")
                        self.assertEqual(headers.get_content_charset(), "utf-8")
                        self.assertEqual(headers["Cache-Control"], "no-store")
                        self.assertEqual(headers["Retry-After"], "30")
                self.assertEqual(request(host, "/", "HEAD")[::2], (503, b""))
            switch(9, "new")
            for host, path, app in sites:
                code, _, body = request(host, path)
                self.assertEqual((code, body), (200, ("new" + app).encode()))
            self.assertTrue(before[1] & release.nginx_workers()[1])
            other[1].set()
            self.assertIn(b"data: done", events.read())

    def test_buffered_body_survives_idle_old_api_after_sse_closes(self):
        with origin() as old, origin() as new, nginx() as (port, switch), ExitStack() as stack:
            switch(old[0], "old")
            stream = HTTPConnection("127.0.0.1", port, timeout=15)
            stack.callback(stream.close)
            stream.request("GET", "/api/v1/events")
            events = stream.getresponse()
            self.assertEqual(events.readline(), b"data: open\n")
            upload = HTTPConnection("127.0.0.1", port, timeout=15)
            stack.callback(upload.close)
            upload.putrequest("POST", "/api/v1/slow")
            upload.putheader("Content-Length", "6")
            upload.putheader("Expect", "100-continue")
            upload.endheaders()
            self.assertIn(b"100 Continue", upload.sock.recv(1024))
            upload.send(b"abc")
            before = switch(new[0], "new")
            # Use a permanently idle TCP observation to isolate the worker barrier.
            with patch.object(release, "api_connections", return_value=False), ThreadPoolExecutor(1) as pool:
                drain = pool.submit(release.drain_api, (str(old[0]),), before)
                try:
                    old[1].set()
                    self.assertIn(b"data: done", events.read())
                    for _ in range(8):
                        self.assertEqual(get(port, "/version"), (200, b"new"))
                        time.sleep(0.5)
                    self.assertFalse(old[2])
                    self.assertFalse(drain.done(), "Retired before the buffered request reached its API")
                    upload.send(b"def")
                    self.assertEqual(upload.getresponse().read(), b"received")
                    self.assertEqual(old[2], [b"abcdef"])
                    self.assertFalse(new[2])
                finally:
                    upload.close()
                    stream.close()
                drain.result(timeout=12)


if __name__ == "__main__":
    unittest.main()
