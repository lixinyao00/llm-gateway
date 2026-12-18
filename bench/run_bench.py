#!/usr/bin/env python3
"""Run three live checks against an isolated Compose deployment (stdlib only)."""

import argparse
from collections import Counter
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timezone
from http.client import HTTPConnection, HTTPSConnection
import json
import math
import os
from pathlib import Path
import platform
from threading import local
import time
from urllib.parse import urlencode, urlsplit
from uuid import uuid4


class Client:
    def __init__(self, url):
        self.url = urlsplit(url.rstrip("/"))
        self.connections = local()

    def request(self, path, token=None, body=None, method=None):
        conn = getattr(self.connections, "conn", None)
        if conn is None:
            connection = HTTPSConnection if self.url.scheme == "https" else HTTPConnection
            conn = connection(self.url.hostname, self.url.port, timeout=15)
            self.connections.conn = conn
        headers = {"Accept": "application/json"}
        if token:
            headers["Authorization"] = "Bearer " + token
        if body is not None:
            headers["Content-Type"] = "application/json"
        payload = None if body is None else json.dumps(body).encode()
        conn.request(method or ("GET" if body is None else "POST"), self.url.path + path, payload, headers)
        response = conn.getresponse()
        raw = response.read()
        try:
            return response.status, json.loads(raw)
        except ValueError:
            return response.status, {"invalidJson": True}

    def ok(self, path, token=None, body=None, method=None):
        status, value = self.request(path, token, body, method)
        require(200 <= status < 300, f"{path.split('?')[0]} returned HTTP {status}")
        return value


def require(condition, message):
    if not condition:
        raise RuntimeError(message)


def chat(client, key, model):
    started = time.perf_counter()
    try:
        status, data = client.request("/v1/chat/completions", key, {
            "model": model, "messages": [{"role": "user", "content": "x"}], "max_tokens": 1,
        })
        result = (status, data.get("error", {}).get("code"), data.get("usage", {}).get("total_tokens"))
    except OSError as error:
        result = (0, type(error).__name__, None)
    return (*result, (time.perf_counter() - started) * 1000)


def load(client, key, model, concurrency, count):
    started = time.perf_counter()
    with ThreadPoolExecutor(max_workers=concurrency) as workers:
        rows = list(workers.map(lambda _: chat(client, key, model), range(count)))
    return rows, time.perf_counter() - started


def summary(rows, elapsed):
    durations = sorted(row[3] for row in rows)
    return (len(rows) / elapsed, sum(durations) / len(rows),
            *(durations[math.ceil(q * len(rows)) - 1] for q in (0.50, 0.95, 0.99)))


def settle(client, token, key_id, count, cost):
    """Check MySQL audit aggregates as well as the exposed key balance."""
    query = "?" + urlencode({"keyId": key_id})
    started = time.monotonic()
    while time.monotonic() - started < 45:
        logs = client.ok("/api/logs" + query + "&size=100", token)
        stats = client.ok("/api/stats/overview" + query, token)
        keys = client.ok("/api/keys", token)
        key = next(row for row in keys if row["id"] == key_id)
        if (logs["total"], stats["callCount"], stats["totalTokens"], stats["totalCostMicros"],
                key["quotaUsedMicros"]) == (count, count, count * 2, cost, cost):
            return time.monotonic() - started, logs["items"]
        time.sleep(0.15)
    raise RuntimeError(f"Key {key_id} audit did not converge to {count} logs and {cost} micros in 45s")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--gateway", default=os.getenv("GATEWAY_URL", "http://127.0.0.1:8080"))
    parser.add_argument("--baseline", default=os.getenv("BASELINE_URL", "http://127.0.0.1:8081"))
    parser.add_argument("--mock-control", default=os.getenv("MOCK_CONTROL_URL", "http://127.0.0.1:8090"))
    parser.add_argument("--mock-internal", default=os.getenv("MOCK_INTERNAL_URL", "http://mock:8090"))
    parser.add_argument("--environment", help="Record the application host or container resources in the report")
    parser.add_argument("--report", type=Path, default=Path(__file__).with_name("BENCHMARK_REPORT.md"))
    args = parser.parse_args()
    gateway, baseline, mock = map(Client, (args.gateway, args.baseline, args.mock_control))
    run_id = uuid4().hex[:10]
    lines = [
        "# llm-gateway 联机压测",
        "",
        f"- UTC 时间 {datetime.now(timezone.utc).isoformat(timespec='seconds')}，运行编号 {run_id}",
        f"- 压测客户端 {platform.system()} {platform.machine()}，Python {platform.python_version()}",
        "- 应用共享 MySQL、Redis 和 RabbitMQ，顺序执行两组负载，独立子 Key，固定 Mock 回复",
        "- 客户端使用 HTTP keep-alive，计时包含完整响应体，分位数使用 nearest-rank",
        "- 基线直查 MySQL 鉴权并同步落库，优化组使用 Redis 鉴权缓存和 RabbitMQ 异步落库。"
        "两组共用 Redis 限流、配额脚本和相同 Mock",
    ]

    if args.environment:
        lines.append(f"- 应用环境 {args.environment}")

    def channel(model, path, weight, suffix):
        return gateway.ok("/api/admin/channels", admin, {
            "name": f"{model}-{suffix}", "provider": "Mock",
            "baseUrl": args.mock_internal.rstrip("/") + path,
            "models": model, "weight": weight, "status": "ENABLED",
        })["id"]

    def key(model, suffix, limit=10_000):
        return gateway.ok("/api/keys", user, {
            "keyName": suffix, "allowedModels": model, "rpmLimit": 10_000,
            "quotaLimitMicros": limit,
        })

    error = None
    try:
        require(gateway.url != baseline.url, "Baseline and optimized gateway must use distinct URLs")
        gateway.ok("/api/health")
        baseline.ok("/api/health")
        delay = mock.ok("/healthz")["delayMs"]
        lines.append(f"- Mock 预设延迟 {delay:g} ms，固定 usage 为 prompt 1、completion 1，单次成本 2 微元")
        admin_password = os.environ.get("ADMIN_PASSWORD")
        require(admin_password, "ADMIN_PASSWORD must be exported")
        admin = gateway.ok("/api/auth/login", body={
            "username": os.getenv("ADMIN_USERNAME", "admin"), "password": admin_password,
        })["token"]
        account = {"username": f"bench-{run_id}", "password": uuid4().hex}
        user_id = gateway.ok("/api/auth/register", body=account)["id"]
        user = gateway.ok("/api/auth/login", body=account)["token"]
        gateway.ok(f"/api/admin/users/{user_id}/quota", admin, {"quotaLimitMicros": 100_000}, "PUT")

        model = f"bench-{run_id}"
        channel(model, "/healthy/v1", 1, "perf")
        lines.extend([
            "", "## 路径对比（每组 50 并发、2,000 请求）", "",
            "| 模式 | 成功 / 总数 | QPS | Avg ms | P50 ms | P95 ms | P99 ms | 响应后审计追平 s |",
            "|---|---:|---:|---:|---:|---:|---:|---:|",
        ])
        for label, client in (("直查 DB + 同步落库", baseline), ("Redis 鉴权 + RabbitMQ 异步落库", gateway)):
            warmup = key(model, label + " 预热")
            warm, _ = load(client, warmup["apiKey"], model, 16, 100)
            require(all(row[:3] == (200, None, 2) for row in warm), f"{label} warm-up failed")
            settle(gateway, user, warmup["id"], 100, 200)
            issued = key(model, label)
            rows, elapsed = load(client, issued["apiKey"], model, 50, 2000)
            counts = Counter(row[0] for row in rows)
            qps, avg, p50, p95, p99 = summary(rows, elapsed)
            require(all(row[:3] == (200, None, 2) for row in rows), f"{label} HTTP outcomes {dict(counts)}")
            waited, _ = settle(gateway, user, issued["id"], 2000, 4000)
            lines.append(f"| {label} | {counts[200]} / 2000 | {qps:.2f} | {avg:.2f} | "
                         f"{p50:.2f} | {p95:.2f} | {p99:.2f} | {waited:.2f} |")

        issued = key(model, "quota", 100)
        rows, _ = load(gateway, issued["apiKey"], model, 100, 200)
        outcomes = Counter(row[:3] for row in rows)
        require(outcomes == {(200, None, 2): 50, (429, "insufficient_quota", None): 150},
                f"unexpected quota outcomes: {dict(outcomes)}")
        settle(gateway, user, issued["id"], 50, 100)
        lines.extend([
            "", "## 配额防超扣（100 并发、200 请求）", "",
            "- 子 Key 配额 100 微元，RPM 10,000。HTTP 200 共有 50 次，"
            "其余 150 次均为 429 insufficient_quota。",
            "- MySQL 审计 50 条，共计 100 Token、100 微元，子 Key 用量 100 微元，透支 0 微元。",
        ])

        model += "-failover"
        mock.ok("/primary/control", body={"fail": False})
        primary = channel(model, "/primary/v1", 1000, "primary")
        standby = channel(model, "/healthy/v1", 1, "standby")
        issued = key(model, "failover")
        previous = mock.ok("/primary/control")["chatCompletions"]
        require(chat(gateway, issued["apiKey"], model)[0] == 200, "primary warm-up failed")
        _, warm_logs = settle(gateway, user, issued["id"], 1, 2)
        require(warm_logs[0]["channelId"] == primary, "warm-up did not hit the primary")
        mock.ok("/primary/control", body={"fail": True})
        probe_count = 0
        probe_success = 0
        opened_after = None
        try:
            for _ in range(30):
                probe_count += 1
                probe_success += chat(gateway, issued["apiKey"], model)[:3] == (200, None, 2)
                states = {row["id"]: row for row in gateway.ok("/api/admin/health/channels", admin)}
                if states[primary]["state"] == "OPEN" and opened_after is None:
                    opened_after = probe_count
                if opened_after is not None and probe_count - opened_after >= 10:
                    break
            failures = mock.ok("/primary/control")["chatCompletions"] - previous - 1
            require(opened_after is not None and failures >= 3, "primary did not open after failures")
            require(probe_success == probe_count, f"failover only succeeded {probe_success}/{probe_count}")
            _, items = settle(gateway, user, issued["id"], probe_count + 1, (probe_count + 1) * 2)
            require(sum(row["channelId"] == standby for row in items) == probe_count,
                    "audit did not attribute all failure-window calls to standby")
            lines.extend([
                "", "## HTTP 500 故障切换", "",
                f"- 主渠道收到 {failures} 次故障请求，第 {opened_after} 个网关探测后观测到 OPEN。",
                f"- 故障窗口 {probe_success}/{probe_count} 成功（{probe_success / probe_count:.0%}），"
                f"其中熔断后继续验证 {probe_count - opened_after} 次。MySQL 日志均归属备用渠道。",
            ])
        finally:
            mock.ok("/primary/control", body={"fail": False})
    except (RuntimeError, OSError, ValueError, KeyError) as failure:
        error = failure
        lines.extend(["", "## 未完成", "", str(failure)])
    else:
        lines.extend(["", "三项联机验收通过。"])
    args.report.write_text("\n".join(lines) + "\n", encoding="utf-8")
    print(f"{args.report}: {'FAILED ' + str(error) if error else 'PASS'}")
    return int(error is not None)


if __name__ == "__main__":
    raise SystemExit(main())
