#!/usr/bin/env python3
"""PROVISIONAL 上报协议的本地 mock 服务器（仅用于开发联调，不是生产接口）。

协议说明见 docs/upstream-api.md。用法：

    python3 tools/mock-upstream/mock_upstream.py --port 8787 \\
        --connection-id dev-connection --secret dev-secret-not-for-production

模拟器内的应用通过 http://10.0.2.2:8787 访问；实机通过开发机的局域网 IP 访问。
可用 --fail 让接口返回 503，用来验证断网缓存与恢复补报。
"""
import argparse
import hashlib
import hmac
import json
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

SCHEMA = "occupancy.provisional.v1"
PATH_VERIFY = "/provisional/v1/connection/verify"
PATH_MINUTES = "/provisional/v1/occupancy/minutes"
MAX_CLOCK_SKEW_SECONDS = 300

records = {}  # record_id -> record，按 record_id 幂等
lock = threading.Lock()
args = None


def sign(secret, method, path, timestamp, body):
    canonical = f"{method}\n{path}\n{timestamp}\n{hashlib.sha256(body).hexdigest()}"
    return hmac.new(secret.encode(), canonical.encode(), hashlib.sha256).hexdigest()


def validate_record(record):
    seconds = record.get("occupancy_seconds")
    if not isinstance(record.get("record_id"), str) or not record["record_id"]:
        return "缺少 record_id"
    if not isinstance(record.get("minute"), str):
        return "缺少 minute"
    if not isinstance(seconds, list) or len(seconds) != 60:
        return "occupancy_seconds 必须恰好 60 个元素"
    for value in seconds:
        if value is not None and (not isinstance(value, int) or isinstance(value, bool) or value < 0):
            return "occupancy_seconds 的元素必须是非负整数或 null"
    return None


class Handler(BaseHTTPRequestHandler):
    def log_message(self, fmt, *a):
        pass

    def reply(self, code, payload):
        data = json.dumps(payload, ensure_ascii=False).encode()
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_POST(self):
        body = self.rfile.read(int(self.headers.get("Content-Length", "0")))
        stamp = time.strftime("%H:%M:%S")
        if args.fail:
            print(f"[{stamp}] {self.path} -> 503（--fail 模式）", flush=True)
            return self.reply(503, {"error": "unavailable"})

        connection_id = self.headers.get("X-Occupancy-Connection-Id", "")
        timestamp = self.headers.get("X-Occupancy-Timestamp", "")
        signature = self.headers.get("X-Occupancy-Signature", "")
        expected = sign(args.secret, "POST", self.path, timestamp, body)
        fresh = timestamp.isdigit() and abs(time.time() - int(timestamp)) <= MAX_CLOCK_SKEW_SECONDS
        if connection_id != args.connection_id or not fresh or not hmac.compare_digest(signature, expected):
            print(f"[{stamp}] {self.path} -> 401 认证失败", flush=True)
            return self.reply(401, {"error": "unauthorized"})

        if self.path == PATH_VERIFY:
            print(f"[{stamp}] 连接测试通过", flush=True)
            return self.reply(200, {"ok": True})
        if self.path != PATH_MINUTES:
            return self.reply(404, {"error": "not found"})

        try:
            payload = json.loads(body)
            assert payload.get("schema") == SCHEMA and isinstance(payload.get("records"), list)
        except Exception:
            return self.reply(400, {"error": "bad request"})

        accepted, rejected = [], []
        with lock:
            for record in payload["records"]:
                problem = validate_record(record) if isinstance(record, dict) else "记录格式错误"
                if problem:
                    rejected.append({"record_id": record.get("record_id", "") if isinstance(record, dict) else "", "reason": problem})
                    continue
                duplicate = record["record_id"] in records
                records.setdefault(record["record_id"], record)
                accepted.append(record["record_id"])
                valid = [v for v in record["occupancy_seconds"] if v is not None]
                summary = f"有效 {len(valid)}/60 秒" + (f"，人数 {min(valid)}~{max(valid)}" if valid else "")
                print(f"[{stamp}] {record['minute']} camera={record.get('camera_id', '')[:8]} {summary}"
                      + ("（重复提交，已忽略）" if duplicate else ""), flush=True)
        print(f"[{stamp}] 本次接收 {len(accepted)} 条，拒绝 {len(rejected)} 条，累计 {len(records)} 条", flush=True)
        self.reply(200, {"accepted": accepted, "rejected": rejected})


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description="Occupancy Tracker provisional 上报协议 mock 服务器")
    parser.add_argument("--port", type=int, default=8787)
    parser.add_argument("--connection-id", default="dev-connection")
    parser.add_argument("--secret", default="dev-secret-not-for-production")
    parser.add_argument("--fail", action="store_true", help="所有请求返回 503，用于验证失败重试")
    args = parser.parse_args()
    print(f"mock 上游服务器监听 0.0.0.0:{args.port}（connection_id={args.connection_id}）", flush=True)
    ThreadingHTTPServer(("0.0.0.0", args.port), Handler).serve_forever()
