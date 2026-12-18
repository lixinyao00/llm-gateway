# llm-gateway Benchmark Report

> **状态：未运行（初始占位）** — 本文件尚未执行任何实测基准，不含真实性能数据。
> 执行 `bench/run_bench.py` 对接独立 compose 项目后会由脚本以真实采集数据覆盖本文件。

## 待执行步骤（父任务在独立 compose 项目上完成）

1. 启动独立 compose 项目（`baseline` profile 的 baseline 容器与优化版网关，共享同一 MySQL / Redis / RabbitMQ 数据），Mock 上游单独监听 `8090`。
2. 配置环境变量：
   - `ADMIN_USERNAME` / `ADMIN_PASSWORD`（仅从环境读取，脚本不硬编码）
   - `BASELINE_URL`（默认 `http://localhost:8081`）
   - `GATEWAY_URL`（默认 `http://localhost:8080`）
   - `MOCK_CONTROL_URL`（默认 `http://localhost:8090`）
   - `MOCK_INTERNAL_URL`（默认 `http://mock:8090`，网关注册渠道时追加 `/primary/v1` 或 `/healthy/v1`）
3. 执行：`python3 bench/run_bench.py`。

## 脚本将执行的真实测量项

| 阶段 | 内容 |
| :--- | :--- |
| 性能对比 | baseline 与优化版各 50 并发、2000 请求，各自独立 key，逐个校验 HTTP 200 与 `usage`（prompt_tokens=1, completion_tokens=1），等待异步审计（logs / stats / quotaUsedMicros）追平 |
| 限流与计费 | 50 rpmLimit key，100 并发、200 请求，校验恰好 50 个成功与 150 个 HTTP 429，等待审计并验证计费（每请求 2 微元） |
| 主故障切换 | 主渠道权重 1000（`/primary/v1`）确保并经 Mock 计数核实被命中；`POST /primary/control {"fail": true}` 后带超时探测，验证健康检查 `OPEN`、成功率与日志中备用渠道 ID |

## 未运行声明

- 当前没有任何实测数字；上表仅描述脚本行为，不代表结果。
- 运行后报告将如实包含拓扑、负载参数、失败项与延迟分位数（p50/p90/p95/p99），任何未采集项显示 `n/a`。
