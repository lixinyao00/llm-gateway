# llm-gateway

面向团队内部的 OpenAI 兼容 API 网关。管理员托管上游凭据，用户使用独立子 Key，在各自的额度内调用多个模型渠道。

![Java 17](https://img.shields.io/badge/Java-17-ED8B00)
![Spring Boot 3.4](https://img.shields.io/badge/Spring_Boot-3.4-6DB33F)
![Vue 3](https://img.shields.io/badge/Vue-3-42B883)
![Redis 7](https://img.shields.io/badge/Redis-7-DC382D)
![RabbitMQ](https://img.shields.io/badge/RabbitMQ-AMQP-FF6600)
![License MIT](https://img.shields.io/badge/License-MIT-blue)

```mermaid
flowchart LR
    U[用户与管理员] --> SPA[Vue 控制台]
    SPA -->|JWT · 角色与归属| MVC[Spring MVC]
    SDK[OpenAI 客户端] -->|虚拟子 Key| GW[网关]
    GW -->|鉴权缓存 · 滑窗 · 双层预扣| R[(Redis 7 + AOF)]
    GW -->|OkHttp · 加权与熔断| A[OpenAI 兼容渠道]
    A -->|JSON 或 SSE + usage| GW
    GW -->|Lua 结算与待投递事件| R
    R -->|发送确认| MQ[RabbitMQ]
    MQ -->|手动 ACK · 幂等事务| DB[(MySQL 8)]
    MQ -->|重试耗尽| DLQ[死信队列]
    MVC --> DB
```

## 联机压测

Apple Silicon 上的 Colima Docker（4 vCPU、6 GiB），真实 MySQL、Redis、RabbitMQ，Mock 固定延迟 5 ms。两组各 50 并发、2,000 请求。

| 模式 | 成功 / 总数 | QPS | Avg ms | P50 ms | P95 ms | P99 ms |
|---|---:|---:|---:|---:|---:|---:|
| 直查 DB + 同步落库 | 2000 / 2000 | 382.13 | 129.71 | 115.63 | 244.29 | 331.68 |
| Redis 鉴权 + RabbitMQ 异步落库 | 2000 / 2000 | 948.41 | 51.99 | 39.86 | 132.10 | 205.50 |

100 并发争抢 50 次调用额度，50 次成功、150 次配额拒绝、透支 0 微元。主渠道注入 500 后，13 次调用全部由备用渠道完成。[压测报告](bench/BENCHMARK_REPORT.md)

## 启动

```bash
cp .env.example .env
# 填写 .env 中的空白密钥和密码，可用 openssl rand -hex 32 生成
docker compose up --build -d --wait
```

访问 [控制台](http://127.0.0.1:8080)。首次启动以 `ADMIN_USERNAME` 和 `ADMIN_PASSWORD` 创建管理员。管理员在「管理后台」添加渠道，填写渠道支持的模型名与上游 API Base URL，例如 `https://api.deepseek.com/v1`，并可在「模型定价」页按官方价格配置每个模型的输入、缓存读取与输出单价（`¥ / 百万 Token`，填 `0` 为免费）。用户注册后获得 `INITIAL_QUOTA_MICROS` 测试额度，在「API Key」页可复制本网关 Base URL、查看模型状态与实时价格并签发子 Key。子 Key 明文只在创建时展示。网关使用 OpenAI 兼容协议，Ollama 的容器可达地址可使用 `http://host.docker.internal:11434/v1`。

使用内置 Mock 时运行 `docker compose --profile bench up -d mock`，创建渠道时将 Provider 设为 `Mock`，Base URL 填 `http://mock:8090/healthy/v1`，模型名填 `mock-model`，API Key 留空。Mock 固定返回两个 Token，支持同步 JSON 和带 usage 的 SSE。

## 接入

```bash
export GATEWAY_URL=http://127.0.0.1:8080
export GATEWAY_KEY=sk-gw-REPLACE_WITH_YOUR_KEY
curl -fsS "$GATEWAY_URL/v1/models" -H "Authorization: Bearer $GATEWAY_KEY"

curl -fsS -N "$GATEWAY_URL/v1/chat/completions" \
  -H "Authorization: Bearer $GATEWAY_KEY" -H 'Content-Type: application/json' \
  -d '{"model":"mock-model","messages":[{"role":"user","content":"你好"}],"max_tokens":32,"stream":true}'
```

```python
import os
from openai import OpenAI

client = OpenAI(base_url=os.environ["GATEWAY_URL"] + "/v1", api_key=os.environ["GATEWAY_KEY"])
response = client.chat.completions.create(
    model="mock-model", messages=[{"role": "user", "content": "你好"}], max_tokens=32,
)
print(response.choices[0].message.content)
```

### Claude Code

在「API Key」页复制 Claude Code Base URL。`ANTHROPIC_BASE_URL` 填到 `/anthropic`，Claude Code 会自行加上 `/v1/messages`。主模型和后台模型都可以填同一个子 Key 允许的模型 ID。

```bash
export ANTHROPIC_BASE_URL=http://127.0.0.1:8080/anthropic
export ANTHROPIC_AUTH_TOKEN=sk-gw-REPLACE_WITH_YOUR_KEY
export ANTHROPIC_MODEL=REPLACE_WITH_YOUR_MODEL_ID
export ANTHROPIC_DEFAULT_HAIKU_MODEL="$ANTHROPIC_MODEL"
export ENABLE_TOOL_SEARCH=false
claude
```

接收 `Authorization: Bearer` 和 `x-api-key`，支持 Messages JSON、SSE、客户端工具调用和结果回传。`GET /anthropic/v1/models` 按子 Key 的模型范围返回目录。`POST /anthropic/v1/messages/count_tokens` 给出本地估算，无上游调用或扣费，计入子 Key 的 RPM。

Anthropic 请求会转换为现有渠道的 OpenAI Chat Completions，复用模型权限、路由、限流、额度和审计。工具调用需要上游模型支持；Anthropic 托管工具、扩展思考和提示词缓存控制不做透传。标记为 DeepSeek 的渠道在此入口使用非思考模式，以便客户端工具结果可以继续下一轮。公网连接应使用 HTTPS。详见 [Claude Code 网关配置](https://code.claude.com/docs/en/llm-gateway-connect)。

## 实现与取舍

- **鉴权。** 控制台 JWT 使用 HS256。账号状态在拦截器内核对。子 Key 仅存 SHA-256 与展示前缀，Redis 对未命中短暂缓存。子 Key 修改、吊销或关联账号状态变更时主动失效缓存，变更期间的查询直接读库。渠道凭据使用 AES-GCM 存储，更换 `APP_JWT_SECRET` 后需要重新录入上游 Key。已有密钥的渠道更换协议、主机或端口时，须提供新密钥或显式清除旧密钥（`clearApiKey: true`）。
- **限流与配额。** Redis ZSET 使用 Redis 服务端时钟做 60 秒滑动窗口。预扣被拒绝时归还本次占用的 RPM 名额；限流脚本异常时切换到有界进程内窗口。配额同时核对账号与子 Key。子 Key 创建时若留空，按当时账号总额度设定固定上限；账号提额后可手动调整子 Key。过期和已撤销的 Key 不阻塞账号降额，过期 Key 恢复使用时须符合当前账号额度。MySQL 更新再次施加余额约束。提额后的 Redis 更新即使暂时失败，新鉴权读到的数据库版本也能修正限值。
- **计价。** `model_pricing` 表由管理员按模型配置官方单价（输入、缓存读取与输出，单位为 `¥ / 百万 Token`，底层以微元整数存储并支持 6 位小数，填 `0` 为免费）；未单独配置的模型沿用默认兜底价 `¥1 / 百万 Token`（1 微元 / Token）。上游调用前按请求字节数、输出上限及最坏输入单价（`max(输入价, 缓存价)`）预扣，可信内置 Mock 按 1 输入 + 1 输出 Token 预扣。结算时优先提取 `prompt_tokens_details.cached_tokens`，兼容 DeepSeek 的 `prompt_cache_hit_tokens`，按非缓存输入、缓存读取与输出分别计费并向上取整到整数微元；缺少 usage 时保留估算费用并标记审计。真实费用超出可用额度时扣除剩余可用部分并返回 429，已开始的 SSE 则发送错误数据帧。
- **路由与连接。** 启用的渠道按模型和权重选路。上游超时、401、429 或 5xx 时尝试备用，默认连续失败三次打开本实例熔断器，30 秒后放行一个探测。遇到上游 401 且备用均无法响应时，网关返回 `502 upstream_auth_failed`。SSE 在首帧发送前可切换渠道，首帧发送后保持同一流。写入失败、Servlet 异步超时和已开启流的心跳可触发上游取消。
- **审计。** 结算和写入 Redis 待投递事件在同一次 Lua 操作内完成。RabbitMQ 确认投递后删除 Redis 待投递事件，消费事务提交后手动 ACK。重复投递通过唯一 request_id 幂等处理。消费最多尝试三次，随后进入 `gateway.audit.dlq`。故障恢复后，运维可通过 [RabbitMQ Shovel](https://www.rabbitmq.com/docs/shovel-dynamic) 将可恢复的消息投回 `gateway.audit`，保持原 request_id 并使用发布确认。应用异常退出留下的预扣会在超时后按估算费用结算。Compose 为 Redis 启用 AOF，Redis 和 MySQL 数据卷应一起保留。
- **账面可见性。** 用户及子 Key 的实时用量包含在途预扣。日志和总览以 MySQL 已提交审计为准。用量页的成功率按已记录的调用计算，鉴权、限流及预扣阶段的拒绝发生在上游调用前。

## 开发与复测

```bash
mvn -B test                         # H2、Mockito 与内嵌 Lua，测试无需中间件
(cd frontend && npm ci && npm run build)
mvn -B -DskipTests package            # 将控制台资源打入 Jar
```

压测建议使用独立 Compose 项目和默认端口（8080、8081、8090）。脚本会创建临时测试用户、渠道和子 Key，并向 Mock 主渠道注入故障。

```bash
docker compose -p llm-gateway-bench --profile bench up --build -d --wait
set -a
. ./.env
set +a
python3 bench/run_bench.py
docker compose -p llm-gateway-bench --profile bench down
```

后端按 `auth`、`console`、`gateway`、`billing`、`config`、`mapper` 和 `model` 组织。数据库表定义见 [schema.sql](src/main/resources/schema.sql)，四页控制台位于 [frontend](frontend/)。
