"""A local HTTP server for the transport test: /status/N answers status N with
the request's method in the body, /empty/N answers N with no body, /big/N
answers N bytes, /stream/N the same without a Content-Length, and every
other path echoes the request as JSON. Prints its port, then serves."""
import http.server
import json
import sys


class Handler(http.server.BaseHTTPRequestHandler):
    def handle_any(self):
        length = int(self.headers.get("Content-Length") or 0)
        body = self.rfile.read(length).decode() if length else None
        parts = self.path.strip("/").split("/")
        if parts[0] == "status":
            self.reply(int(parts[1]), self.command.encode())
        elif parts[0] == "empty":
            self.reply(int(parts[1]), b"")
        elif parts[0] == "big":
            self.reply(200, b"x" * int(parts[1]))
        elif parts[0] == "stream":
            # HTTP/1.0 with no Content-Length: the body ends when the connection does
            self.send_response(200)
            self.end_headers()
            self.wfile.write(b"x" * int(parts[1]))
        else:
            echo = {"method": self.command, "path": self.path, "body": body,
                    "headers": {k.lower(): v for k, v in self.headers.items()}}
            self.reply(200, json.dumps(echo).encode())

    def reply(self, status, data):
        self.send_response(status)
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    do_GET = do_POST = do_PUT = do_PATCH = do_DELETE = handle_any

    def log_message(self, *args):
        pass


server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
print(server.server_address[1], flush=True)
server.serve_forever()
