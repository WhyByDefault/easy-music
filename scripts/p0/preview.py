"""把断网样本容器的试听页临时转发到宿主回环地址。"""
import argparse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

from check_package import CLIENT, docker


class Preview(BaseHTTPRequestHandler):
    def do_GET(self):
        if self.path not in ("/", "/v1/info", "/v1/audio/1?quality=original", "/v1/audio/1?quality=128"):
            self.send_error(404)
            return
        member = "X-P0-Member: demo\r\n" if self.headers.get("X-P0-Member") == "demo" else ""
        request = f"GET {self.path} HTTP/1.0\r\nHost: localhost\r\n{member}\r\n"
        self.wfile.write(docker("exec", "-i", self.server.container, "bash", "-c", CLIENT, data=request.encode()))


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("container")
    args = parser.parse_args()
    with ThreadingHTTPServer(("127.0.0.1", 0), Preview) as server:
        server.container = args.container
        print(f"http://127.0.0.1:{server.server_port}/", flush=True)
        try:
            server.serve_forever()
        except KeyboardInterrupt:
            pass
