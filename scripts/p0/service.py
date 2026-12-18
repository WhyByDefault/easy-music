"""通过回环 HTTP 使用临时数据目录，计时包含进程创建与首次健康请求。"""
import http.client
import json
import os
from pathlib import Path
import selectors
import socket
import subprocess
import time

BINARY = Path(os.environ.get("P0_BINARY", "server/bin/p0")).resolve()


def request(port, method, path, data=None, status=200, member="demo", connection=None):
    conn = connection or http.client.HTTPConnection("127.0.0.1", port, timeout=15)
    try:
        body = json.dumps(data, ensure_ascii=False).encode() if data is not None else None
        headers = {"Content-Type": "application/json"}
        if path != "health" and member:
            headers["X-P0-Member"] = member
        conn.request(method, "/v1/" + path, body, headers)
        response = conn.getresponse()
        result = json.loads(response.read())
        if response.status != status:
            raise AssertionError((path, response.status, result))
        if not response.getheader("X-Request-Id") or response.getheader("Cache-Control") != "no-store":
            raise AssertionError("JSON 响应缺少追踪或防缓存头")
        if status >= 400:
            if not (result["status"] == status and result["detail"] and result["code"]
                    and result["requestId"] == response.getheader("X-Request-Id")):
                raise AssertionError(result)
        return result
    finally:
        if connection is None:
            conn.close()


def wire(port, method, path, member="demo"):
    """直读至连接关闭，避免 HTTP 客户端自动忽略 HEAD 或 204 的非法正文。"""
    message = (f"{method} /v1/{path} HTTP/1.1\r\nHost: localhost\r\nX-P0-Member: {member}\r\n"
               "Authorization: Bearer private-header\r\nX-Request-Id: private-client-id\r\n"
               "Connection: close\r\n\r\n")
    with socket.create_connection(("127.0.0.1", port), timeout=5) as conn:
        conn.sendall(message.encode())
        with conn.makefile("rb") as raw:
            status = int(raw.readline().split()[1])
            headers = http.client.parse_headers(raw)
            return status, headers, raw.read()


class Service:
    def __init__(self, directory, port=0, *args, stderr=None):
        self.stderr = stderr
        self.directory = directory
        self.port = port
        self.args = args

    def __enter__(self):
        start = time.monotonic_ns()
        self.process = subprocess.Popen(
            [BINARY, "-data", self.directory, "-port", str(self.port), *self.args],
            stdout=subprocess.PIPE, stderr=self.stderr, text=True)
        try:
            with selectors.DefaultSelector() as selector:
                selector.register(self.process.stdout, selectors.EVENT_READ)
                if not selector.select(15):
                    raise TimeoutError("启动超时")
            address = self.process.stdout.readline().strip()
            host, port = address.split(":")
            if host != "127.0.0.1":
                raise AssertionError(host)
            self.port = int(port)
            if self.call("GET", "health") != {"ready": True}:
                raise AssertionError("未就绪")
            self.start_ms = (time.monotonic_ns() - start) / 1e6
            return self
        except BaseException:
            self.process.kill()
            self.process.wait()
            self.process.stdout.close()
            raise

    def call(self, method, path, data=None, status=200):
        return request(self.port, method, path, data, status)

    def __exit__(self, *exc):
        try:
            if self.process.poll() is None:
                self.process.terminate()
                if self.process.wait(8):
                    raise AssertionError("退出异常")
        finally:
            if self.process.poll() is None:
                self.process.kill()
                self.process.wait()
            self.process.stdout.close()
