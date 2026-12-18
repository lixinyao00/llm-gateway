# llm-gateway 联机压测

- UTC 时间 2026-12-18T17:55:58+00:00，运行编号 56879ffc4d
- 压测客户端 Darwin arm64，Python 3.9.6
- 应用共享 MySQL、Redis 和 RabbitMQ，顺序执行两组负载，独立子 Key，固定 Mock 回复
- 客户端使用 HTTP keep-alive，计时包含完整响应体，分位数使用 nearest-rank
- 基线直查 MySQL 鉴权并同步落库，优化组使用 Redis 鉴权缓存和 RabbitMQ 异步落库。两组共用 Redis 限流、配额脚本和相同 Mock
- 应用环境 Apple Silicon 上的 Colima Docker，Linux arm64，4 vCPU，配置 6 GiB
- Mock 预设延迟 5 ms，固定 usage 为 prompt 1、completion 1，单次成本 2 微元

## 路径对比（每组 50 并发、2,000 请求）

| 模式 | 成功 / 总数 | QPS | Avg ms | P50 ms | P95 ms | P99 ms | 响应后审计追平 s |
|---|---:|---:|---:|---:|---:|---:|---:|
| 直查 DB + 同步落库 | 2000 / 2000 | 382.13 | 129.71 | 115.63 | 244.29 | 331.68 | 0.04 |
| Redis 鉴权 + RabbitMQ 异步落库 | 2000 / 2000 | 948.41 | 51.99 | 39.86 | 132.10 | 205.50 | 2.51 |

## 配额防超扣（100 并发、200 请求）

- 子 Key 配额 100 微元，RPM 10,000。HTTP 200 共有 50 次，其余 150 次均为 429 insufficient_quota。
- MySQL 审计 50 条，共计 100 Token、100 微元，子 Key 用量 100 微元，透支 0 微元。

## HTTP 500 故障切换

- 主渠道收到 3 次故障请求，第 3 个网关探测后观测到 OPEN。
- 故障窗口 13/13 成功（100%），其中熔断后继续验证 10 次。MySQL 日志均归属备用渠道。

三项联机验收通过。
