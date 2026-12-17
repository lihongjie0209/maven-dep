"""Exercise sync, replay and multi-conflict handling against a loopback Maven repository."""
from hashlib import sha256
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from subprocess import run
from tempfile import TemporaryDirectory
from threading import Thread
import sys

files = {}
writes = []


class Repository(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def do_GET(self):
        body = files.get(self.path)
        self.send_response(404 if body is None else 200)
        self.end_headers()
        if body is not None:
            self.wfile.write(body)

    def do_PUT(self):
        assert self.headers["If-None-Match"] == "*"
        writes.append(self.path)
        if self.path in files:
            self.send_response(412)
        else:
            files[self.path] = self.rfile.read(int(self.headers["Content-Length"]))
            self.send_response(201)
        self.end_headers()


cli, project, repo = sys.argv[1:]
with TemporaryDirectory() as tmp, ThreadingHTTPServer(("127.0.0.1", 0), Repository) as server:
    Thread(target=server.serve_forever, daemon=True).start()
    url = f"http://127.0.0.1:{server.server_port}/hosted/"
    out = Path(tmp) / "out"
    run([cli, "sync", project, "--offline", "--local-repo", repo, "-o", out, "-r", url],
        check=True, stdout=-1)
    manifest = (out / "SHA256SUMS").read_text().splitlines()
    assert len(manifest) == len(files) == len(writes) > 2
    for line in manifest:
        digest, name = line.split("  ", 1)
        assert sha256(files["/hosted/" + name]).hexdigest() == digest
    replay = [cli, "upload", out, "-r", url]
    run(replay, check=True)
    conflicts = list(files)[::len(files)//2][:2]
    for key in conflicts:
        files[key] = b"different"
    result = run(replay, stderr=-1, text=True)
    assert result.returncode == 4
    assert all(key.removeprefix("/hosted/") in result.stderr for key in conflicts)
    assert len(writes) == len(files)
    print(f"Checked {len(files)} files, two conflicts, zero overwrites")
    server.shutdown()
