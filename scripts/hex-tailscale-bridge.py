#!/usr/bin/env python3
"""Hex Tailscale Bridge: forwards authenticated WAV transcriptions over Tailscale
(and localhost for Android emulator testing) to the running desktop Hex local API.

Dynamically reads ~/.local/share/hex/local-api.json on every request so it survives
desktop Hex restarts and updates without recompiling Hex.
"""

import argparse
import email.parser
import email.policy
import http.client
import json
import os
import secrets
import socket
import sys
import threading
import urllib.parse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

LOCAL_API_PATH = Path.home() / ".local" / "share" / "hex" / "local-api.json"
TOKEN_PATH = Path.home() / ".config" / "hex" / "bridge-token"
MAX_AUDIO_BYTES = 25 * 1024 * 1024  # 25 MB


def load_or_create_bridge_token(path: Path) -> str:
    if path.is_file():
        token = path.read_text(encoding="utf-8").strip()
        if token:
            return token
    path.parent.mkdir(parents=True, exist_ok=True)
    token = "hex_bridge_" + secrets.token_hex(24)
    path.write_text(token + "\n", encoding="utf-8")
    os.chmod(path, 0o600)
    return token


def read_hex_local_api() -> tuple[int, str] | None:
    if not LOCAL_API_PATH.is_file():
        return None
    try:
        data = json.loads(LOCAL_API_PATH.read_text(encoding="utf-8"))
        port = int(data["port"])
        token = str(data["token"])
        return port, token
    except Exception:
        return None


def forward_to_hex(method: str, path: str, body: bytes | None = None, content_type: str | None = None, timeout: float = 60.0):
    info = read_hex_local_api()
    if info is None:
        return 503, {"error": "hex-not-running"}
    port, hex_token = info
    headers = {"Authorization": f"Bearer {hex_token}"}
    if content_type:
        headers["Content-Type"] = content_type
    if body is not None:
        headers["Content-Length"] = str(len(body))
    conn = http.client.HTTPConnection("127.0.0.1", port, timeout=timeout)
    try:
        conn.request(method, path, body=body, headers=headers)
        resp = conn.getresponse()
        raw = resp.read()
        try:
            parsed = json.loads(raw.decode("utf-8")) if raw else {}
        except Exception:
            parsed = {"raw": raw.decode("utf-8", errors="replace")}
        return resp.status, parsed
    except Exception as exc:
        return 502, {"error": f"hex-unreachable: {exc}"}
    finally:
        conn.close()


def resolve_active_model() -> tuple[str, str]:
    """Ask desktop Hex's /models for the currently selected model (id, display_name)."""
    status, data = forward_to_hex("GET", "/models", timeout=3.0)
    if status == 200 and isinstance(data, dict):
        models = data.get("models")
        if isinstance(models, list):
            for m in models:
                if isinstance(m, dict) and m.get("selected"):
                    return str(m.get("id", "whisper_large_v3_turbo")), str(m.get("name", "Whisper large-v3-turbo"))
            for m in models:
                if isinstance(m, dict) and m.get("installed"):
                    return str(m.get("id", "whisper_large_v3_turbo")), str(m.get("name", "Whisper large-v3-turbo"))
    return "whisper_large_v3_turbo", "Whisper large-v3-turbo"


def ensure_model_param(query: str) -> str:
    params = urllib.parse.parse_qs(query, keep_blank_values=False)
    if "model" not in params:
        model_id, _ = resolve_active_model()
        params["model"] = [model_id]
    return urllib.parse.urlencode(params, doseq=True)


def make_handler(expected_token: str):
    class BridgeHandler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"

        def log_message(self, fmt, *args):
            sys.stderr.write(f"[hex-bridge] {self.client_address[0]} - {fmt % args}\n")

        def _send_json(self, status: int, payload: dict):
            raw = json.dumps(payload).encode("utf-8")
            self.send_response(status)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(raw)))
            self.send_header("Connection", "close")
            self.end_headers()
            self.wfile.write(raw)

        def _check_auth(self) -> bool:
            auth = self.headers.get("Authorization", "")
            if not auth.startswith("Bearer "):
                self._send_json(401, {"error": "unauthorized"})
                return False
            supplied = auth[len("Bearer "):].strip()
            if not secrets.compare_digest(supplied, expected_token):
                self._send_json(401, {"error": "unauthorized"})
                return False
            return True

        def do_GET(self):
            if not self._check_auth():
                return
            parsed = urllib.parse.urlsplit(self.path)
            if parsed.path == "/health":
                status, data = forward_to_hex("GET", "/health", timeout=3.0)
                if status == 200:
                    model_id, model_name = resolve_active_model()
                    if isinstance(data, dict):
                        data["model"] = {"id": model_id, "name": model_name}
                    self._send_json(200, {"ok": True, "hex": data})
                else:
                    self._send_json(503, {"ok": False, "detail": data})
                return
            self._send_json(404, {"error": "not-found"})

        def do_POST(self):
            if not self._check_auth():
                return
            parsed = urllib.parse.urlsplit(self.path)
            content_length = int(self.headers.get("Content-Length", "0") or "0")
            if content_length <= 0 or content_length > MAX_AUDIO_BYTES:
                self._send_json(413 if content_length > MAX_AUDIO_BYTES else 400, {"error": "invalid-content-length"})
                return
            body = self.rfile.read(content_length)

            if parsed.path == "/transcriptions":
                qs = ensure_model_param(parsed.query)
                status, data = forward_to_hex("POST", f"/transcriptions?{qs}", body=body, content_type="audio/wav")
                self._send_json(status, data)
                return

            if parsed.path == "/v1/audio/transcriptions":
                # OpenAI-compatible multipart endpoint (works with OpenWisp & other clients)
                content_type = self.headers.get("Content-Type", "")
                wav_bytes, lang = extract_multipart_audio(content_type, body)
                if not wav_bytes:
                    self._send_json(400, {"error": "missing-audio-file"})
                    return
                base_qs = f"language={urllib.parse.quote(lang)}" if lang else ""
                qs = ensure_model_param(base_qs)
                status, data = forward_to_hex("POST", f"/transcriptions?{qs}", body=wav_bytes, content_type="audio/wav")
                if status == 200:
                    self._send_json(200, {"text": data.get("transcript", "")})
                else:
                    self._send_json(status, data)
                return

            self._send_json(404, {"error": "not-found"})

    return BridgeHandler


def extract_multipart_audio(content_type: str, body: bytes) -> tuple[bytes | None, str | None]:
    if "multipart/form-data" not in content_type:
        return None, None
    header = f"Content-Type: {content_type}\r\nMIME-Version: 1.0\r\n\r\n".encode("utf-8")
    msg = email.parser.BytesParser(policy=email.policy.default).parsebytes(header + body)
    if not msg.is_multipart():
        return None, None
    wav_bytes = None
    lang = None
    for part in msg.iter_parts():
        name = part.get_param("name", header="content-disposition")
        if name == "file":
            wav_bytes = part.get_payload(decode=True)
        elif name == "language":
            val = part.get_content()
            if isinstance(val, str) and val.strip():
                lang = val.strip()
    return wav_bytes, lang


def main():
    parser = argparse.ArgumentParser(description="Hex Tailscale transcription bridge")
    parser.add_argument("--bind", action="append", default=[], help="IP address to bind (repeatable)")
    parser.add_argument("--port", type=int, default=7842, help="TCP port (default: 7842)")
    parser.add_argument("--token-file", default=str(TOKEN_PATH), help="Path to bearer token file")
    args = parser.parse_args()

    binds = args.bind or ["127.0.0.1"]
    token = load_or_create_bridge_token(Path(args.token_file))
    handler_cls = make_handler(token)

    servers = []
    threads = []
    for host in binds:
        server = ThreadingHTTPServer((host, args.port), handler_cls)
        server.daemon_threads = True
        servers.append(server)
        sys.stderr.write(f"[hex-bridge] Listening on http://{host}:{args.port}\n")
        t = threading.Thread(target=server.serve_forever, daemon=True)
        t.start()
        threads.append(t)

    try:
        for t in threads:
            t.join()
    except KeyboardInterrupt:
        for s in servers:
            s.shutdown()


if __name__ == "__main__":
    main()
