package dev.llmgateway.gateway;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.llmgateway.auth.KeyIdentity;
import dev.llmgateway.billing.AuditEvent;
import dev.llmgateway.billing.AuditRelay;
import dev.llmgateway.billing.ModelPricingService;
import dev.llmgateway.billing.QuotaService;
import dev.llmgateway.config.ApiErrors;
import dev.llmgateway.config.ApiException;
import dev.llmgateway.config.AppProperties;
import dev.llmgateway.model.UpstreamChannel;
import dev.llmgateway.model.ApiCallLog;
import okhttp3.Call;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okio.BufferedSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.ResponseEntity;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.stereotype.Service;
import org.springframework.web.context.request.async.DeferredResult;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.atomic.AtomicReference;

@Service
public class ChatProxy {
    private static final Logger log = LoggerFactory.getLogger(ChatProxy.class);
    private static final MediaType JSON = MediaType.get("application/json");
    private static final org.springframework.http.MediaType UTF8_SSE =
            new org.springframework.http.MediaType("text", "event-stream", StandardCharsets.UTF_8);
    private static final long REQUEST_TIMEOUT_MS = 120_000;
    private final ChannelRouter router;
    private final ChannelSecrets secrets;
    private final SlidingWindowLimiter limiter;
    private final QuotaService quota;
    private final ModelPricingService pricing;
    private final AuditRelay audit;
    private final OkHttpClient http;
    private final ObjectMapper json;
    private final ThreadPoolTaskExecutor io;
    private final ThreadPoolTaskScheduler heartbeats;

    public ChatProxy(ChannelRouter router, ChannelSecrets secrets, SlidingWindowLimiter limiter,
                     QuotaService quota, ModelPricingService pricing, AuditRelay audit, OkHttpClient http, ObjectMapper json,
                     ThreadPoolTaskExecutor io, @Qualifier("streamHeartbeats") ThreadPoolTaskScheduler heartbeats) {
        this.router = router;
        this.secrets = secrets;
        this.limiter = limiter;
        this.quota = quota;
        this.pricing = pricing;
        this.audit = audit;
        this.http = http;
        this.json = json;
        this.io = io;
        this.heartbeats = heartbeats;
    }

    public DeferredResult<Object> forward(KeyIdentity key, ChatRequest chat, String requestId) {
        return forward(key, chat, requestId, null);
    }

    DeferredResult<Object> forwardAnthropic(KeyIdentity key, ChatRequest chat, String requestId) {
        return forward(key, chat, requestId, new AnthropicResponse(json, chat.model(), requestId));
    }

    long countTokens(KeyIdentity key, ChatRequest chat, String requestId) {
        authorizeModel(key, chat.model());
        admitRate(key, requestId);
        // OpenAI-compatible channels do not share a tokenizer. Use a UTF-8 byte estimate for context planning.
        return (chat.estimatedPromptTokens() + 2) / 3;
    }

    private DeferredResult<Object> forward(KeyIdentity key, ChatRequest chat, String requestId,
                                           AnthropicResponse anthropic) {
        var candidates = authorizeModel(key, chat.model());
        var available = candidates.stream().filter(router::canRoute).toList();
        if (available.isEmpty()) {
            throw new ApiException(503, "model_temporarily_unavailable", "All enabled channels for this model are temporarily unavailable");
        }
        admitRate(key, requestId);
        boolean mock = available.stream().allMatch(channel -> "mock".equalsIgnoreCase(channel.provider));
        ModelPricingService.PriceRate rate = pricing.rateFor(chat.model());
        long reserved = mock
                ? rate.costMicros(1L, 0L, 1L)
                : rate.estimateReserveMicros(chat.estimatedPromptTokens(), chat.estimatedCompletionTokens());
        Session session = new Session(key, chat, requestId, rate, reserved, anthropic);
        try {
            quota.reserve(key, session.event(504, session.reserved, ApiCallLog.RECOVERED_RESERVATION));
        } catch (ApiException rejected) {
            limiter.release(key.keyId(), requestId);
            throw rejected;
        }
        session.result.onTimeout(session::cancelBeforeStream);
        session.result.onError(error -> session.cancelBeforeStream());
        session.result.onCompletion(session::cancelBeforeStream);
        try {
            io.execute(() -> session.run(new ArrayList<>(available)));
        } catch (RejectedExecutionException busy) {
            session.finish(null, ApiException.unavailable("Upstream workers are busy"));
        }
        return session.result;
    }

    private List<UpstreamChannel> authorizeModel(KeyIdentity key, String model) {
        var allowed = ModelNames.parse(key.allowedModels());
        if (!allowed.isEmpty() && !allowed.contains(model)) {
            throw new ApiException(403, "model_not_allowed", "API key does not allow this model");
        }
        var candidates = router.candidates(model);
        if (candidates.isEmpty()) {
            throw new ApiException(404, "model_not_found", "Model not found");
        }
        return candidates;
    }

    private void admitRate(KeyIdentity key, String requestId) {
        if (!limiter.allow(key.keyId(), key.rpmLimit(), requestId)) {
            throw new ApiException(429, "rate_limit_exceeded", "API key RPM limit exceeded");
        }
    }

    private final class Session {
        private final KeyIdentity key;
        private final ChatRequest chat;
        private final String id;
        private final ModelPricingService.PriceRate rate;
        private final long reserved;
        private final AnthropicResponse anthropic;
        private final long started = System.nanoTime();
        private final DeferredResult<Object> result;
        private final AtomicReference<Call> call = new AtomicReference<>();
        private volatile boolean cancelled;
        private volatile SseEmitter emitter;
        private ScheduledFuture<?> heartbeat;
        private Long channelId;
        private boolean consumed;
        private long promptTokens = -1;
        private long cachedTokens;
        private long completionTokens;
        private List<ObjectNode> streamEnd = List.of();

        private Session(KeyIdentity key, ChatRequest chat, String id,
                        ModelPricingService.PriceRate rate, long reserved, AnthropicResponse anthropic) {
            this.key = key;
            this.chat = chat;
            this.id = id;
            this.rate = rate;
            this.reserved = reserved;
            this.anthropic = anthropic;
            result = new DeferredResult<>(REQUEST_TIMEOUT_MS, response(ApiException.unavailable("Gateway timed out")));
        }

        private void run(List<UpstreamChannel> remaining) {
            String body;
            try {
                body = exchange(remaining);
            } catch (ApiException failure) {
                finish(null, failure);
                return;
            } catch (RuntimeException failure) {
                log.warn("Request {} stopped ({})", id, failure.getClass().getSimpleName());
                finish(null, ApiException.unavailable("Gateway temporarily unavailable"));
                return;
            }
            finish(body, null);
        }

        private String exchange(List<UpstreamChannel> remaining) {
            ChannelRouter.Attempt attempt;
            Long rejectedCredentialsChannel = null;
            while (!cancelled && (attempt = router.next(remaining)) != null) {
                var channel = attempt.channel();
                channelId = channel.id;
                try {
                    var endpoint = HttpUrl.get(channel.baseUrl + "/chat/completions");
                    var builder = new Request.Builder().url(endpoint)
                            .header("Accept", chat.stream() ? "text/event-stream" : "application/json")
                            .post(RequestBody.create(payload(channel, endpoint), JSON));
                    if (channel.apiKey != null) {
                        builder.header("Authorization", "Bearer " + secrets.decrypt(channel.apiKey));
                    }
                    Call upstream = http.newCall(builder.build());
                    upstream.timeout().deadlineNanoTime(started + Duration.ofSeconds(115).toNanos());
                    call.set(upstream);
                    if (cancelled) {
                        upstream.cancel();
                        attempt.abandon();
                        break;
                    }
                    try (Response response = upstream.execute()) {
                        int status = response.code();
                        if (status == 401) {
                            rejectedCredentialsChannel = channel.id;
                            attempt.failure();
                            continue;
                        }
                        if (status == 429 || status >= 500) {
                            attempt.failure();
                            continue;
                        }
                        if (!response.isSuccessful()) {
                            if (status >= 400 && status < 500) {
                                log.warn("Upstream channel {} returned HTTP {} for request {}", channel.id, status, id);
                                attempt.success();
                                throw new ApiException(status, "upstream_rejected", "Upstream rejected the request");
                            }
                            throw new IOException("Unexpected upstream response status");
                        }

                        String body = chat.stream() ? stream(response) : completion(response);
                        attempt.success();
                        return body;
                    }
                } catch (IOException failure) {
                    if (cancelled) {
                        attempt.abandon();
                        break;
                    }
                    attempt.failure();
                    if (emitter != null) {
                        throw new ApiException(502, "upstream_stream_error", "Upstream stream interrupted");
                    }
                } catch (RuntimeException failure) {
                    attempt.abandon();
                    throw failure;
                } finally {
                    call.set(null);
                }
            }
            if (!cancelled && rejectedCredentialsChannel != null) {
                channelId = rejectedCredentialsChannel;
                throw new ApiException(502, "upstream_auth_failed", "Upstream channel rejected its credentials");
            }
            throw ApiException.unavailable("No healthy upstream channel responded");
        }

        private String payload(UpstreamChannel channel, HttpUrl endpoint) throws IOException {
            if (anthropic == null || !("deepseek".equalsIgnoreCase(channel.provider)
                    || "api.deepseek.com".equals(endpoint.host()))) {
                return chat.payload();
            }
            // DeepSeek otherwise requires reasoning_content to round-trip alongside tool calls.
            var body = (ObjectNode) json.readTree(chat.payload());
            body.putObject("thinking").put("type", "disabled");
            return body.toString();
        }

        private String completion(Response response) throws IOException {
            BufferedSource source = response.body().source();
            if (source.request(8_388_609)) {
                throw new IOException("Upstream JSON is too large");
            }
            String body = source.readUtf8();
            JsonNode tree = parseCompletion(body);
            var reported = reportedUsage(tree);
            if (anthropic != null) {
                body = anthropic.completion(tree.path("choices").path(0), reported == null ? usage() : reported).toString();
            }
            recordUsage(reported);
            consumed = true;
            return body;
        }

        private String stream(Response response) throws IOException {
            if (!response.header("Content-Type", "").toLowerCase(Locale.ROOT).startsWith("text/event-stream")) {
                throw new IOException("Upstream did not return SSE");
            }
            BufferedSource source = response.body().source();
            AnthropicResponse.Stream converted = anthropic == null ? null : anthropic.new Stream();
            SseEmitter.SseEventBuilder frame = SseEmitter.event();
            StringBuilder data = new StringBuilder();
            int frameSize = 0;
            while (!cancelled) {
                String line = source.readUtf8LineStrict(1_048_576);
                frameSize += line.length() + 1;
                if (frameSize > 1_048_576) {
                    throw new IOException("Upstream SSE event is too large");
                }
                if (line.isEmpty()) {
                    if (!data.isEmpty()) {
                        String payload = data.substring(0, data.length() - 1);
                        if ("[DONE]".equals(payload.strip())) {
                            if (emitter == null) {
                                throw new IOException("Upstream stream ended before a completion chunk");
                            }
                            if (converted != null) {
                                streamEnd = converted.end(usage());
                            }
                            return null;
                        }
                        JsonNode tree = parseCompletion(payload);
                        var reported = reportedUsage(tree);
                        if (converted == null) {
                            recordUsage(reported);
                            consumed = true;
                            startStream();
                            frame.data(payload, org.springframework.http.MediaType.TEXT_PLAIN);
                        } else {
                            var events = converted.chunk(tree.path("choices").path(0), reported == null ? usage() : reported);
                            recordUsage(reported);
                            consumed = true;
                            startStream();
                            sendAnthropic(events);
                        }
                    }
                    if (converted == null && emitter != null && frameSize > 1) {
                        send(frame);
                    }
                    data.setLength(0);
                    frame = SseEmitter.event();
                    frameSize = 0;
                    continue;
                }
                int colon = line.indexOf(':');
                String field = colon < 0 ? line : line.substring(0, colon);
                String value = colon < 0 ? "" : line.substring(colon + 1);
                if (value.startsWith(" ")) {
                    value = value.substring(1);
                }
                switch (field) {
                    case "data" -> data.append(value).append('\n');
                    case "event" -> frame.name(value);
                    case "id" -> frame.id(value);
                    case "retry" -> {
                        if (value.matches("[0-9]{1,9}")) {
                            frame.reconnectTime(Long.parseLong(value));
                        }
                    }
                    case "" -> frame.comment(value);
                    default -> { }
                }
            }
            throw new IOException("Client disconnected");
        }

        private JsonNode parseCompletion(String payload) throws IOException {
            JsonNode tree = json.readTree(payload);
            if (tree == null || !tree.isObject() || tree.hasNonNull("error")) {
                throw new IOException("Invalid upstream completion");
            }
            JsonNode choices = tree.path("choices");
            boolean content = choices.isArray() && !choices.isEmpty()
                    && choices.get(0).path(chat.stream() ? "delta" : "message").isObject();
            boolean usageFrame = chat.stream() && emitter != null && choices.isArray() && choices.isEmpty()
                    && reportedUsage(tree) != null;
            if (!content && !usageFrame) {
                throw new IOException("Invalid upstream completion choices");
            }
            return tree;
        }

        private void recordUsage(AnthropicResponse.Usage reported) {
            if (reported != null) {
                promptTokens = reported.prompt();
                cachedTokens = reported.cached();
                completionTokens = reported.output();
            }
        }

        private AnthropicResponse.Usage usage() {
            return new AnthropicResponse.Usage(Math.max(0, promptTokens), cachedTokens, completionTokens);
        }

        private void startStream() throws IOException {
            if (emitter != null) {
                return;
            }
            var stream = new SseEmitter(REQUEST_TIMEOUT_MS);
            stream.onCompletion(this::cancel);
            stream.onTimeout(() -> {
                cancel();
                stream.complete();
            });
            stream.onError(error -> cancel());
            emitter = stream;
            if (!result.setResult(ResponseEntity.ok().header("Cache-Control", "no-cache")
                    .header("X-Accel-Buffering", "no").contentType(UTF8_SSE)
                    .body(stream))) {
                cancel();
                throw new IOException("Client disconnected before SSE");
            }
            heartbeat = heartbeats.scheduleAtFixedRate(() -> {
                if (!cancelled) {
                    try {
                        send(SseEmitter.event().comment("keep-alive"));
                    } catch (IOException failure) {
                        stream.completeWithError(failure);
                    }
                }
            }, Instant.now().plusSeconds(2), Duration.ofSeconds(2));
        }

        private void send(SseEmitter.SseEventBuilder event) throws IOException {
            try {
                emitter.send(event);
            } catch (IOException | IllegalStateException failure) {
                cancel();
                throw new IOException("Client disconnected", failure);
            }
        }

        private void sendAnthropic(List<ObjectNode> events) throws IOException {
            for (ObjectNode event : events) {
                send(SseEmitter.event().name(event.path("type").asText())
                        .data(event.toString(), org.springframework.http.MediaType.TEXT_PLAIN));
            }
        }

        private void cancelBeforeStream() {
            if (emitter == null) {
                cancel();
            }
        }

        private void cancel() {
            cancelled = true;
            Call upstream = call.get();
            if (upstream != null) {
                upstream.cancel();
            }
        }

        private void finish(String body, ApiException error) {
            if (heartbeat != null) {
                heartbeat.cancel(false);
            }
            boolean estimated = promptTokens < 0 && consumed;
            long expected = promptTokens >= 0
                    ? rate.costMicros(promptTokens, cachedTokens, completionTokens)
                    : estimated ? reserved : 0;
            try {
                String detail = cancelled ? "Client disconnected or timed out" : error != null ? error.getMessage() : null;
                if (estimated) {
                    detail = detail == null ? ApiCallLog.ESTIMATED_USAGE : detail + "; " + ApiCallLog.ESTIMATED_USAGE;
                }
                long charged = audit.settle(event(cancelled ? 499 : error == null ? 200 : error.status, expected, detail));
                if (charged < expected) {
                    error = new ApiException(429, "insufficient_quota", "Actual usage exceeds available quota");
                }
            } catch (RuntimeException failure) {
                log.warn("Settlement unavailable for request {} ({})", id, failure.getClass().getSimpleName());
                error = ApiException.unavailable("Quota settlement temporarily unavailable");
            }
            if (emitter == null) {
                result.setResult(error == null
                        ? ResponseEntity.ok().contentType(org.springframework.http.MediaType.APPLICATION_JSON).body(body)
                        : response(error));
            } else if (!cancelled) {
                try {
                    if (anthropic != null && error == null) {
                        sendAnthropic(streamEnd);
                    } else if (anthropic != null) {
                        send(SseEmitter.event().name("error").data(json.writeValueAsString(ApiErrors.anthropic(error, id)),
                                org.springframework.http.MediaType.TEXT_PLAIN));
                    } else if (error == null) {
                        send(SseEmitter.event().data("[DONE]", org.springframework.http.MediaType.TEXT_PLAIN));
                    } else {
                        send(SseEmitter.event().data(json.writeValueAsString(ApiErrors.openAi(error)),
                                org.springframework.http.MediaType.TEXT_PLAIN));
                    }
                    emitter.complete();
                } catch (IOException failure) {
                    emitter.completeWithError(failure);
                }
            }
        }

        private ResponseEntity<?> response(ApiException error) {
            var body = anthropic == null ? ApiErrors.openAi(error) : ApiErrors.anthropic(error, id);
            return ResponseEntity.status(error.status).body(body);
        }

        private AuditEvent event(int status, long cost, String error) {
            return new AuditEvent(id, key.userId(), key.keyId(), channelId, chat.model(),
                    Math.max(0, promptTokens), promptTokens >= 0 ? cachedTokens : 0L, completionTokens, cost,
                    Duration.ofNanos(System.nanoTime() - started).toMillis(), status, chat.stream(), error, Instant.now());
        }
    }

    private static AnthropicResponse.Usage reportedUsage(JsonNode tree) {
        JsonNode usage = tree.path("usage");
        JsonNode prompt = usage.path("prompt_tokens");
        JsonNode completion = usage.path("completion_tokens");
        if (!validTokens(prompt) || !validTokens(completion)) {
            return null;
        }
        long promptTokens = prompt.longValue();
        return new AnthropicResponse.Usage(promptTokens, extractCachedTokens(usage, promptTokens), completion.longValue());
    }

    private static long extractCachedTokens(JsonNode usage, long promptTokens) {
        JsonNode detailsCached = usage.path("prompt_tokens_details").path("cached_tokens");
        if (validTokens(detailsCached)) {
            return Math.min(detailsCached.longValue(), promptTokens);
        }
        JsonNode deepseekCached = usage.path("prompt_cache_hit_tokens");
        if (validTokens(deepseekCached)) {
            return Math.min(deepseekCached.longValue(), promptTokens);
        }
        return 0L;
    }

    private static boolean validTokens(JsonNode tokens) {
        return tokens.isIntegralNumber() && tokens.canConvertToLong()
                && tokens.longValue() >= 0 && tokens.longValue() <= AppProperties.MAX_QUOTA;
    }

}
