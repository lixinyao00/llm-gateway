#!/usr/bin/env python3
"""Standard-library OpenAI-compatible mock upstream for the benchmark.

Serves the standard OpenAI endpoints (``/v1/chat/completions`` and
``/v1/models``) both at the root and below two independent base paths:

    /primary/v1/...
    /healthy/v1/...

Environment variables:
    MOCK_HOST        bind address (default: 0.0.0.0)
    MOCK_PORT        bind port (default: 8090)
    MOCK_DELAY_MS    artificial delay before a chat completion response,
                     milliseconds (default: 5; set 0 to disable)
    MOCK_MODEL       model id advertised by /v1/models (default: mock-model)

Control endpoints (never routed through the gateway):
    POST /primary/control   JSON {"fail": true|false, "reset": true|false}
    POST /healthy/control   JSON {"fail": true|false, "reset": true|false}
    GET  /primary/control   returns {"fail": bool, "requests": int, "chatCompletions": int}
    GET  /healthy/control   same for the healthy path
    GET  /healthz           liveness probe

When ``fail`` is enabled for a base path, every chat completion under that base
path answers HTTP 500 with an OpenAI-style error body.  When healthy, the
answer is deterministic and tiny:

    usage = {"prompt_tokens": 1, "completion_tokens": 1, "total_tokens": 2}

Streaming (``"stream": true``) emits standard ``chat.completion.chunk`` SSE
frames, a final usage-only chunk, and ``data: [DONE]``.
"""

from __future__ import annotations

import argparse
import json
import os
import signal
import sys
import threading
import time
import uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Any, Dict, List, Optional, Tuple
from urllib.parse import urlsplit

DEFAULT_DELAY_MS = 5
CONTENT_TEXT = "ok"


def _now_ms() -> float:
    return time.monotonic() * 1000.0


class UpstreamState:
    """Thread-safe mutable state for one base path (primary / healthy)."""

    def __init__(self, name: str) -> None:
        self.name = name
        self._lock = threading.Lock()
        self.fail = False
        self.requests = 0
        self.chat_completions = 0

    def snapshot(self) -> Dict[str, Any]:
        with self._lock:
            return {
                "name": self.name,
                "fail": self.fail,
                "requests": self.requests,
                "chatCompletions": self.chat_completions,
            }

    def set_fail(self, fail: bool) -> Dict[str, Any]:
        with self._lock:
            self.fail = bool(fail)
            return {
                "name": self.name,
                "fail": self.fail,
                "requests": self.requests,
                "chatCompletions": self.chat_completions,
            }

    def reset(self) -> None:
        with self._lock:
            self.requests = 0
            self.chat_completions = 0

    def record_request(self) -> None:
        with self._lock:
            self.requests += 1

    def is_failing(self) -> bool:
        with self._lock:
            return self.fail

    def record_chat(self) -> bool:
        """Count a chat completion request; return whether it should fail."""
        with self._lock:
            self.chat_completions += 1
            return self.fail


class MockConfig:
    def __init__(self, host: str, port: int, delay_ms: float, model: str) -> None:
        self.host = host
        self.port = port
        self.delay_ms = max(0.0, float(delay_ms))
        self.model = model
        self.primary = UpstreamState("primary")
        self.healthy = UpstreamState("healthy")


def _route_state(cfg: MockConfig, path: str) -> Tuple[Optional[UpstreamState], str]:
    """Split an incoming path into (upstream state, remainder path).

    ``/primary/v1/...`` -> (primary, ``/v1/...``)
    ``/healthy/v1/...`` -> (healthy, ``/v1/...``)
    ``/v1/...``         -> (None, ``/v1/...``)
    anything else       -> (None, original path)
    """
    if path.startswith("/primary/v1/") or path == "/primary/v1":
        return cfg.primary, path[len("/primary"):]
    if path.startswith("/healthy/v1/") or path == "/healthy/v1":
        return cfg.healthy, path[len("/healthy"):]
    return None, path


def build_completion(model: str, request_id: str) -> Dict[str, Any]:
    created = int(time.time())
    return {
        "id": request_id,
        "object": "chat.completion",
        "created": created,
        "model": model,
        "choices": [
            {
                "index": 0,
                "message": {"role": "assistant", "content": CONTENT_TEXT},
                "finish_reason": "stop",
            }
        ],
        "usage": {"prompt_tokens": 1, "completion_tokens": 1, "total_tokens": 2},
    }


def build_sse_frames(model: str, request_id: str) -> List[Dict[str, Any]]:
    created = int(time.time())
    base = {"id": request_id, "object": "chat.completion.chunk", "created": created, "model": model}
    return [
        dict(base, choices=[{"index": 0, "delta": {"role": "assistant", "content": ""}, "finish_reason": None}]),
        dict(base, choices=[{"index": 0, "delta": {"content": CONTENT_TEXT}, "finish_reason": None}]),
        dict(base, choices=[{"index": 0, "delta": {}, "finish_reason": "stop"}]),
        dict(
            base,
            choices=[],
            usage={"prompt_tokens": 1, "completion_tokens": 1, "total_tokens": 2},
        ),
    ]


def render_sse(model: str, request_id: str) -> bytes:
    frames = build_sse_frames(model, request_id)
    body = "".join("data: " + json.dumps(frame, separators=(",", ":")) + "\n\n" for frame in frames)
    body += "data: [DONE]\n\n"
    return body.encode("utf-8")


class MockHandler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    server_version = "MockUpstream/1.0"
    cfg: MockConfig  # injected on the server class

    # Silence per-request stderr logging to keep benchmark logs readable.
    def log_message(self, fmt: str, *args: Any) -> None:  # noqa: A003
        if os.environ.get("MOCK_VERBOSE", "").lower() in ("1", "true", "yes"):
            sys.stderr.write("[mock] " + (fmt % args) + "\n")

    # -- helpers -----------------------------------------------------------
    def _read_body(self) -> bytes:
        length_header = self.headers.get("Content-Length")
        if length_header is None:
            if self.headers.get("Transfer-Encoding", "").lower() == "chunked":
                return self._read_chunked()
            return b""
        try:
            length = int(length_header)
        except ValueError:
            length = 0
        if length <= 0:
            return b""
        return self.rfile.read(length)

    def _read_chunked(self) -> bytes:
        chunks: List[bytes] = []
        while True:
            line = self.rfile.readline().strip()
            if not line:
                break
            try:
                size = int(line.split(b";", 1)[0], 16)
            except ValueError:
                break
            if size == 0:
                self.rfile.readline()
                break
            chunks.append(self.rfile.read(size))
            self.rfile.read(2)  # trailing CRLF
        return b"".join(chunks)

    def _send_json(self, status: int, payload: Any) -> None:
        body = json.dumps(payload, separators=(",", ":")).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Connection", "close")
        self.end_headers()
        try:
            self.wfile.write(body)
        except (BrokenPipeError, ConnectionResetError):
            pass
        self.close_connection = True

    def _send_bytes(self, status: int, body: bytes, content_type: str, extra: Optional[Dict[str, str]] = None) -> None:
        self.send_response(status)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Connection", "close")
        if extra:
            for key, value in extra.items():
                self.send_header(key, value)
        self.end_headers()
        try:
            self.wfile.write(body)
        except (BrokenPipeError, ConnectionResetError):
            pass
        self.close_connection = True

    def _error(self, status: int, message: str, err_type: str = "invalid_request_error") -> None:
        self._send_json(status, {"error": {"message": message, "type": err_type, "param": None, "code": None}})

    # -- routing -----------------------------------------------------------
    def do_GET(self) -> None:  # noqa: N802
        path = urlsplit(self.path).path
        if path == "/healthz":
            self._send_json(200, {"ok": True, "model": self.cfg.model, "delayMs": self.cfg.delay_ms})
            return
        if path in ("/primary/control", "/healthy/control", "/control"):
            self._handle_control_get(path)
            return
        state, rest = _route_state(self.cfg, path)
        if state is not None:
            state.record_request()
        if rest == "/v1/models":
            self._send_json(
                200,
                {
                    "object": "list",
                    "data": [
                        {
                            "id": self.cfg.model,
                            "object": "model",
                            "created": int(time.time()),
                            "owned_by": "mock",
                        }
                    ],
                },
            )
            return
        if rest in ("/v1", "/"):
            self._send_json(200, {"ok": True, "service": "mock-upstream", "model": self.cfg.model})
            return
        self._error(404, "not found: " + path, "not_found_error")

    def do_POST(self) -> None:  # noqa: N802
        path = urlsplit(self.path).path
        if path in ("/primary/control", "/healthy/control", "/control"):
            self._handle_control_post(path)
            return
        state, rest = _route_state(self.cfg, path)
        if state is not None:
            state.record_request()
        if rest != "/v1/chat/completions":
            # Drain any request body so the connection closes cleanly.
            self._read_body()
            self._error(404, "not found: " + path, "not_found_error")
            return
        raw = self._read_body()
        try:
            payload = json.loads(raw.decode("utf-8")) if raw else {}
        except (UnicodeDecodeError, json.JSONDecodeError):
            self._error(400, "request body must be valid JSON")
            return
        if not isinstance(payload, dict):
            self._error(400, "request body must be a JSON object")
            return

        should_fail = state.record_chat() if state is not None else False

        # Delay the response; for streaming this models time-to-first-token.
        if self.cfg.delay_ms > 0:
            time.sleep(self.cfg.delay_ms / 1000.0)

        if should_fail:
            self._error(500, "mock upstream forced failure", "server_error")
            return

        model = str(payload.get("model") or self.cfg.model)
        request_id = "chatcmpl-mock-" + uuid.uuid4().hex[:24]
        stream = bool(payload.get("stream"))

        if stream:
            body = render_sse(model, request_id)
            self._send_bytes(
                200,
                body,
                "text/event-stream; charset=utf-8",
                {"Cache-Control": "no-cache", "X-Accel-Buffering": "no"},
            )
        else:
            self._send_json(200, build_completion(model, request_id))

    # -- control endpoints -------------------------------------------------
    def _target_state(self, path: str) -> Tuple[UpstreamState, List[UpstreamState]]:
        if path == "/primary/control":
            return self.cfg.primary, [self.cfg.primary]
        if path == "/healthy/control":
            return self.cfg.healthy, [self.cfg.healthy]
        # Generic /control applies to both upstreams.
        return self.cfg.primary, [self.cfg.primary, self.cfg.healthy]

    def _handle_control_get(self, path: str) -> None:
        meta = {"model": self.cfg.model, "delayMs": self.cfg.delay_ms}
        if path == "/control":
            self._send_json(
                200,
                {
                    "ok": True,
                    "primary": self.cfg.primary.snapshot(),
                    "healthy": self.cfg.healthy.snapshot(),
                    **meta,
                },
            )
            return
        target, _ = self._target_state(path)
        snap = target.snapshot()
        snap["ok"] = True
        snap.update(meta)
        self._send_json(200, snap)

    def _handle_control_post(self, path: str) -> None:
        raw = self._read_body()
        try:
            payload = json.loads(raw.decode("utf-8")) if raw else {}
        except (UnicodeDecodeError, json.JSONDecodeError):
            self._error(400, "control body must be valid JSON")
            return
        if not isinstance(payload, dict):
            self._error(400, "control body must be a JSON object")
            return
        target, states = self._target_state(path)
        if "fail" in payload:
            target.set_fail(bool(payload["fail"]))
        if bool(payload.get("reset")):
            for st in states:
                st.reset()
        meta = {"model": self.cfg.model, "delayMs": self.cfg.delay_ms}
        if path == "/control":
            self._send_json(
                200,
                {
                    "ok": True,
                    "primary": self.cfg.primary.snapshot(),
                    "healthy": self.cfg.healthy.snapshot(),
                    **meta,
                },
            )
            return
        snap = target.snapshot()
        snap["ok"] = True
        snap.update(meta)
        self._send_json(200, snap)


class MockServer(ThreadingHTTPServer):
    allow_reuse_address = True
    daemon_threads = True
    request_queue_size = 256

    def __init__(self, cfg: MockConfig) -> None:
        self.cfg = cfg

        handler_cls = type("BoundMockHandler", (MockHandler,), {"cfg": cfg})
        super().__init__((cfg.host, cfg.port), handler_cls)


def _env_float(name: str, default: float) -> float:
    raw = os.environ.get(name)
    if raw is None or raw.strip() == "":
        return default
    try:
        return float(raw)
    except ValueError:
        return default


def parse_args(argv: Optional[List[str]] = None) -> argparse.Namespace:
    parser = argparse.ArgumentParser(
        description="OpenAI-compatible mock upstream (stdlib) for the llm-gateway benchmark.",
        epilog=(
            "Environment variables: MOCK_HOST (0.0.0.0), MOCK_PORT (8090), "
            "MOCK_DELAY_MS (5), MOCK_MODEL (mock-model). CLI flags override them."
        ),
    )
    parser.add_argument("--host", default=os.environ.get("MOCK_HOST", "0.0.0.0"), help="Bind address (env MOCK_HOST, default 0.0.0.0)")
    parser.add_argument("--port", type=int, default=int(_env_float("MOCK_PORT", 8090)), help="Bind port (env MOCK_PORT, default 8090)")
    parser.add_argument(
        "--delay-ms",
        type=float,
        default=_env_float("MOCK_DELAY_MS", DEFAULT_DELAY_MS),
        help="Artificial delay before answering chat completions in ms (env MOCK_DELAY_MS, default 5)",
    )
    parser.add_argument("--model", default=os.environ.get("MOCK_MODEL", "mock-model"), help="Model id advertised by /v1/models (env MOCK_MODEL, default mock-model)")
    return parser.parse_args(argv)


def main(argv: Optional[List[str]] = None) -> int:
    args = parse_args(argv)
    cfg = MockConfig(host=args.host, port=args.port, delay_ms=args.delay_ms, model=args.model)
    try:
        server = MockServer(cfg)
    except OSError as exc:
        sys.stderr.write("mock_upstream: failed to bind %s:%s: %s\n" % (args.host, args.port, exc))
        return 1

    def _shutdown(signum: int, _frame: Any) -> None:
        threading.Thread(target=server.shutdown, daemon=True).start()

    if threading.current_thread() is threading.main_thread():
        signal.signal(signal.SIGTERM, _shutdown)
        signal.signal(signal.SIGINT, _shutdown)

    sys.stdout.write(
        "mock_upstream listening on http://%s:%d (delay_ms=%g, model=%s); paths: /v1, /primary/v1, /healthy/v1\n"
        % (args.host, server.server_address[1], cfg.delay_ms, cfg.model)
    )
    sys.stdout.flush()
    try:
        server.serve_forever(poll_interval=0.2)
    finally:
        server.server_close()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
