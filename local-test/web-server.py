#!/usr/bin/env python3
import http.server
import os
import socketserver
import urllib.error
import urllib.request
from functools import partial

PORT = int(os.environ.get("WEB_PORT", "3000"))
ENGINE = os.environ.get("ENGINE_URL", "http://localhost:8099")
PAGES = os.path.join(os.path.dirname(os.path.abspath(__file__)), "web")


class Handler(http.server.SimpleHTTPRequestHandler):
    def do_POST(self):
        if not self.path.startswith("/api/"):
            self.send_error(404)
            return

        body = self.rfile.read(int(self.headers.get("Content-Length", 0)))
        request = urllib.request.Request(ENGINE + self.path, body, {"Content-Type": "application/json"})
        try:
            with urllib.request.urlopen(request, timeout=30) as response:
                self.forward(response.status, response.read())
        except urllib.error.HTTPError as error:
            self.forward(error.code, error.read())
        except urllib.error.URLError:
            self.forward(502, b'{"error": {"code": "ENGINE_UNREACHABLE", "message": "The service is not running."}}')

    def end_headers(self):
        self.send_header("Cache-Control", "no-store")
        super().end_headers()

    def forward(self, status, body):
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)


class Server(http.server.ThreadingHTTPServer):
    def server_bind(self):
        socketserver.TCPServer.server_bind(self)
        self.server_name, self.server_port = self.server_address[:2]


if __name__ == "__main__":
    server = Server(("127.0.0.1", PORT), partial(Handler, directory=PAGES))
    print(f"Open http://localhost:{PORT}", flush=True)
    server.serve_forever()
