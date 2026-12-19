package dev.llmgateway.gateway;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.llmgateway.auth.KeyIdentity;
import dev.llmgateway.billing.AuditEvent;
import dev.llmgateway.billing.AuditRelay;
import dev.llmgateway.billing.ModelPricingService;
import dev.llmgateway.billing.QuotaService;
import dev.llmgateway.config.ApiException;
import dev.llmgateway.model.UpstreamChannel;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.http.ResponseEntity;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class SseFailoverTest {
    @Test
    void quotaRejectionReleasesTheRpmSlotAndOpenChannelsSkipAdmission() {
        var model = channel(1, "primary");
        var router = mock(ChannelRouter.class);
        var limiter = mock(SlidingWindowLimiter.class);
        var quota = mock(QuotaService.class);
        var audit = mock(AuditRelay.class);
        var proxy = new ChatProxy(router, mock(ChannelSecrets.class), limiter, quota, defaultPricing(), audit, new OkHttpClient(),
                new ObjectMapper(), immediateExecutor(), mock(ThreadPoolTaskScheduler.class));
        var key = new KeyIdentity(2, 1, "mock", 1, 500, 0, 1, 500, 0, 1, null);
        var request = new ChatRequest("mock", false, "{}", 1000, 24);
        when(router.candidates("mock")).thenReturn(List.of(model));
        assertThatThrownBy(() -> proxy.forward(key, request, "no-route")).isInstanceOfSatisfying(ApiException.class,
                error -> assertThat(error.code).isEqualTo("model_temporarily_unavailable"));
        verifyNoInteractions(limiter, quota, audit);

        when(router.canRoute(model)).thenReturn(true);
        when(limiter.allow(2, 1, "quota-rejected")).thenReturn(true);
        doThrow(new ApiException(429, "insufficient_quota", "Too little quota")).when(quota).reserve(eq(key), any());
        assertThatThrownBy(() -> proxy.forward(key, request, "quota-rejected")).isInstanceOfSatisfying(ApiException.class,
                error -> assertThat(error.code).isEqualTo("insufficient_quota"));
        verify(limiter).release(2, "quota-rejected");
        verifyNoInteractions(audit);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void upstreamAuthFailureCountsAndOnlyReturns502WithoutBackup(boolean withBackup) throws Exception {
        var json = new ObjectMapper();
        var primary = channel(1, "primary");
        var backup = channel(2, "backup");
        var breaker = new CircuitBreaker(3, Duration.ofSeconds(30), System::nanoTime);
        var backupBreaker = new CircuitBreaker(3, Duration.ofSeconds(30), System::nanoTime);
        var router = mock(ChannelRouter.class);
        var attempts = new ArrayDeque<ChannelRouter.Attempt>();
        attempts.add(new ChannelRouter.Attempt(primary, breaker, breaker.acquire()));
        if (withBackup) {
            attempts.add(new ChannelRouter.Attempt(backup, backupBreaker, backupBreaker.acquire()));
        }
        when(router.candidates("mock")).thenReturn(withBackup ? List.of(primary, backup) : List.of(primary));
        when(router.canRoute(any())).thenReturn(true);
        when(router.next(any())).thenAnswer(call -> attempts.poll());
        var http = new OkHttpClient.Builder().addInterceptor(chain -> {
            boolean rejected = chain.request().url().host().equals("primary");
            String body = rejected ? "{}" : """
                    {"choices":[{"message":{"content":"ok"}}],"usage":{"prompt_tokens":1,"completion_tokens":1}}
                    """;
            return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(rejected ? 401 : 200).message(rejected ? "Unauthorized" : "OK")
                    .body(ResponseBody.create(body, MediaType.get("application/json"))).build();
        }).build();
        var limiter = mock(SlidingWindowLimiter.class);
        when(limiter.allow(2, 60, "test")).thenReturn(true);
        var audit = mock(AuditRelay.class);
        when(audit.settle(any())).thenAnswer(call -> call.<AuditEvent>getArgument(0).costMicros());
        var proxy = new ChatProxy(router, mock(ChannelSecrets.class), limiter, mock(QuotaService.class),
                defaultPricing(), audit, http, json, immediateExecutor(), mock(ThreadPoolTaskScheduler.class));
        var input = (ObjectNode) json.readTree("""
                {"model":"mock","max_tokens":8,"messages":[{"role":"user","content":"hi"}]}
                """);
        var key = new KeyIdentity(2, 1, "mock", 60, 100, 0, 1, 100, 0, 1, null);

        var result = (ResponseEntity<?>) proxy.forward(key, ChatRequest.from(input), "test").getResult();
        assertThat(result.getStatusCode().value()).isEqualTo(withBackup ? 200 : 502);
        if (!withBackup) {
            assertThat(json.valueToTree(result.getBody()).at("/error/code").asText()).isEqualTo("upstream_auth_failed");
        }
        assertThat(breaker.snapshot().failures()).isEqualTo(1);
        var captured = ArgumentCaptor.forClass(AuditEvent.class);
        verify(audit).settle(captured.capture());
        assertThat(captured.getValue().channelId()).isEqualTo(withBackup ? 2L : 1L);
        assertThat(captured.getValue().costMicros()).isEqualTo(withBackup ? 2L : 0L);
    }

    @Test
    void invalidFirstFrameFailsOverWithoutChargingThePrimary() throws Exception {
        var json = new ObjectMapper();
        var primary = channel(1, "primary");
        var backup = channel(2, "backup");
        var router = mock(ChannelRouter.class);
        var breaker = new CircuitBreaker(1, Duration.ofSeconds(30), System::nanoTime);
        var backupBreaker = new CircuitBreaker(1, Duration.ofSeconds(30), System::nanoTime);
        when(router.candidates("mock")).thenReturn(List.of(primary, backup));
        when(router.canRoute(any())).thenReturn(true);
        when(router.next(any())).thenReturn(new ChannelRouter.Attempt(primary, breaker, breaker.acquire()),
                new ChannelRouter.Attempt(backup, backupBreaker, backupBreaker.acquire()));
        var http = new OkHttpClient.Builder().addInterceptor(chain -> {
            var request = chain.request();
            var buffer = new Buffer();
            request.body().writeTo(buffer);
            assertThat(json.readTree(buffer.readUtf8()).path("stream_options").path("include_usage").asBoolean()).isTrue();
            String frames = request.url().host().equals("primary") ? "data: {}\n\n" : """
                    data: {"choices":[{"delta":{"content":"你好"}}]}

                    data: {"choices":[],"usage":{"prompt_tokens":2,"completion_tokens":3}}

                    data: [DONE]

                    """;
            return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .header("Content-Type", "text/event-stream").body(ResponseBody.create(frames,
                            MediaType.get("text/event-stream"))).build();
        }).build();
        var limiter = mock(SlidingWindowLimiter.class);
        when(limiter.allow(2, 60, "test")).thenReturn(true);
        var audit = mock(AuditRelay.class);
        when(audit.settle(any())).thenAnswer(call -> call.<AuditEvent>getArgument(0).costMicros());
        var proxy = new ChatProxy(router, mock(ChannelSecrets.class), limiter, mock(QuotaService.class),
                defaultPricing(), audit, http, json, immediateExecutor(), mock(ThreadPoolTaskScheduler.class));

        var key = new KeyIdentity(2, 1, "mock", 60, 100, 0, 1, 100, 0, 1, null);
        var input = (ObjectNode) json.readTree("""
                {"model":"mock","stream":true,"max_tokens":8,"messages":[{"role":"user","content":"hi"}]}
                """);
        var result = (ResponseEntity<?>) proxy.forward(key, ChatRequest.from(input), "test").getResult();
        assertThat(result.getBody()).isInstanceOf(SseEmitter.class);
        assertThat(result.getHeaders().getContentType().getCharset()).isEqualTo(java.nio.charset.StandardCharsets.UTF_8);
        assertThat(breaker.snapshot().state()).isEqualTo(CircuitBreaker.State.OPEN);

        var captured = ArgumentCaptor.forClass(AuditEvent.class);
        verify(audit).settle(captured.capture());
        assertThat(captured.getValue().channelId()).isEqualTo(2);
        assertThat(captured.getValue().costMicros()).isEqualTo(5);
        assertThat(captured.getValue().httpStatus()).isEqualTo(200);
    }

    @Test
    void perModelPricingBillsCachedTokensAndFreeModelsAccurately() throws Exception {
        var json = new ObjectMapper();
        var primary = channel(1, "primary");
        var breaker = new CircuitBreaker(3, Duration.ofSeconds(30), System::nanoTime);
        var router = mock(ChannelRouter.class);
        when(router.candidates(anyString())).thenReturn(List.of(primary));
        when(router.canRoute(primary)).thenReturn(true);
        when(router.next(any())).thenAnswer(call -> new ChannelRouter.Attempt(primary, breaker, breaker.acquire()));

        var pricing = mock(ModelPricingService.class);
        var rate = new ModelPricingService.PriceRate(2_000_000L, 200_000L, 8_000_000L, true, null);
        var free = new ModelPricingService.PriceRate(0L, 0L, 0L, true, null);
        when(pricing.rateFor("deepseek-chat")).thenReturn(rate);
        when(pricing.rateFor("ollama-free")).thenReturn(free);

        // Ceiling for fractional cost: 1 cached token at ¥0.2 / 1M -> 1 micro (never 0)
        assertThat(rate.costMicros(1, 1, 0)).isEqualTo(1L);

        // 1) Sync OpenAI prompt_tokens_details.cached_tokens: (200*2M + 800*0.2M + 500*8M) / 1M = 4560 micros
        var syncHttp = new OkHttpClient.Builder().addInterceptor(chain -> {
            String body = """
                    {"choices":[{"message":{"content":"ok"}}],
                     "usage":{"prompt_tokens":1000,"completion_tokens":500,
                              "prompt_tokens_details":{"cached_tokens":800}}}
                    """;
            return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(200).message("OK").body(ResponseBody.create(body, MediaType.get("application/json"))).build();
        }).build();
        var limiter = mock(SlidingWindowLimiter.class);
        when(limiter.allow(anyLong(), anyInt(), anyString())).thenReturn(true);
        var audit = mock(AuditRelay.class);
        when(audit.settle(any())).thenAnswer(call -> call.<AuditEvent>getArgument(0).costMicros());
        var syncProxy = new ChatProxy(router, mock(ChannelSecrets.class), limiter, mock(QuotaService.class),
                pricing, audit, syncHttp, json, immediateExecutor(), mock(ThreadPoolTaskScheduler.class));
        var key = new KeyIdentity(2, 1, "", 60, 100_000, 0, 1, 100_000, 0, 1, null);
        var syncInput = (ObjectNode) json.readTree("""
                {"model":"deepseek-chat","max_tokens":100,"messages":[{"role":"user","content":"hi"}]}
                """);
        syncProxy.forward(key, ChatRequest.from(syncInput), "req-sync").getResult();
        var syncCaptor = ArgumentCaptor.forClass(AuditEvent.class);
        verify(audit).settle(syncCaptor.capture());
        assertThat(syncCaptor.getValue().promptTokens()).isEqualTo(1000);
        assertThat(syncCaptor.getValue().cachedTokens()).isEqualTo(800);
        assertThat(syncCaptor.getValue().completionTokens()).isEqualTo(500);
        assertThat(syncCaptor.getValue().costMicros()).isEqualTo(4560);

        // 2) SSE DeepSeek prompt_cache_hit_tokens: (400*2M + 600*0.2M + 250*8M) / 1M = 2920 micros
        var sseHttp = new OkHttpClient.Builder().addInterceptor(chain -> {
            String frames = """
                    data: {"choices":[{"delta":{"content":"hi"}}]}

                    data: {"choices":[],"usage":{"prompt_tokens":1000,"prompt_cache_hit_tokens":600,"completion_tokens":250}}

                    data: [DONE]

                    """;
            return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(200).message("OK").header("Content-Type", "text/event-stream")
                    .body(ResponseBody.create(frames, MediaType.get("text/event-stream"))).build();
        }).build();
        var sseAudit = mock(AuditRelay.class);
        when(sseAudit.settle(any())).thenAnswer(call -> call.<AuditEvent>getArgument(0).costMicros());
        var sseProxy = new ChatProxy(router, mock(ChannelSecrets.class), limiter, mock(QuotaService.class),
                pricing, sseAudit, sseHttp, json, immediateExecutor(), mock(ThreadPoolTaskScheduler.class));
        var sseInput = (ObjectNode) json.readTree("""
                {"model":"deepseek-chat","stream":true,"max_tokens":100,"messages":[{"role":"user","content":"hi"}]}
                """);
        sseProxy.forward(key, ChatRequest.from(sseInput), "req-sse").getResult();
        var sseCaptor = ArgumentCaptor.forClass(AuditEvent.class);
        verify(sseAudit).settle(sseCaptor.capture());
        assertThat(sseCaptor.getValue().cachedTokens()).isEqualTo(600);
        assertThat(sseCaptor.getValue().costMicros()).isEqualTo(2920);

        // 3) Free model reserves 0 and bills 0
        var freeQuota = mock(QuotaService.class);
        var freeAudit = mock(AuditRelay.class);
        when(freeAudit.settle(any())).thenAnswer(call -> call.<AuditEvent>getArgument(0).costMicros());
        var freeProxy = new ChatProxy(router, mock(ChannelSecrets.class), limiter, freeQuota,
                pricing, freeAudit, syncHttp, json, immediateExecutor(), mock(ThreadPoolTaskScheduler.class));
        var freeInput = (ObjectNode) json.readTree("""
                {"model":"ollama-free","max_tokens":100,"messages":[{"role":"user","content":"hi"}]}
                """);
        freeProxy.forward(key, ChatRequest.from(freeInput), "req-free").getResult();
        var reserveCaptor = ArgumentCaptor.forClass(AuditEvent.class);
        verify(freeQuota).reserve(eq(key), reserveCaptor.capture());
        assertThat(reserveCaptor.getValue().costMicros()).isZero();
        var freeCaptor = ArgumentCaptor.forClass(AuditEvent.class);
        verify(freeAudit).settle(freeCaptor.capture());
        assertThat(freeCaptor.getValue().costMicros()).isZero();
    }

    @Test
    void chatRequestAcceptsNullOptionalsLargeOutputLimitAndDualTokenLimits() throws Exception {
        var json = new ObjectMapper();

        // Large output limit for coding agents (e.g. 65536)
        var large = ChatRequest.from((ObjectNode) json.readTree("""
                {"model":"m","max_tokens":65536,"messages":[{"role":"user","content":"hi"}]}
                """));
        assertThat(large.estimatedCompletionTokens()).isEqualTo(65536);

        // JSON null optional fields are accepted and stripped
        var nulls = ChatRequest.from((ObjectNode) json.readTree("""
                {"model":"m","stream":null,"max_tokens":null,"max_completion_tokens":null,"n":null,"stream_options":null,"messages":[{"role":"user","content":"hi"}]}
                """));
        assertThat(nulls.stream()).isFalse();
        assertThat(nulls.estimatedCompletionTokens()).isEqualTo(ChatRequest.DEFAULT_MAX_OUTPUT_TOKENS);
        var nullsNode = json.readTree(nulls.payload());
        assertThat(nullsNode.has("stream")).isFalse();
        assertThat(nullsNode.has("max_completion_tokens")).isFalse();
        assertThat(nullsNode.has("n")).isFalse();
        assertThat(nullsNode.has("stream_options")).isFalse();
        assertThat(nullsNode.path("max_tokens").asInt()).isEqualTo(ChatRequest.DEFAULT_MAX_OUTPUT_TOKENS);

        // stream: true with stream_options: null injects include_usage = true
        var streamNullOpts = ChatRequest.from((ObjectNode) json.readTree("""
                {"model":"m","stream":true,"stream_options":null,"messages":[{"role":"user","content":"hi"}]}
                """));
        assertThat(json.readTree(streamNullOpts.payload()).path("stream_options").path("include_usage").asBoolean()).isTrue();

        // Both max_tokens and max_completion_tokens non-null: keep max_completion_tokens, remove redundant max_tokens
        var dual = ChatRequest.from((ObjectNode) json.readTree("""
                {"model":"m","max_tokens":4096,"max_completion_tokens":65536,"messages":[{"role":"user","content":"hi"}]}
                """));
        var dualNode = json.readTree(dual.payload());
        assertThat(dualNode.has("max_tokens")).isFalse();
        assertThat(dualNode.path("max_completion_tokens").asInt()).isEqualTo(65536);
        assertThat(dual.estimatedCompletionTokens()).isEqualTo(65536);

        // stream: false strips stream_options
        var nonStreamOpts = ChatRequest.from((ObjectNode) json.readTree("""
                {"model":"m","stream":false,"stream_options":{"include_usage":true},"messages":[{"role":"user","content":"hi"}]}
                """));
        assertThat(json.readTree(nonStreamOpts.payload()).has("stream_options")).isFalse();

        // Invalid values still throw 400
        assertThatThrownBy(() -> ChatRequest.from((ObjectNode) json.readTree("""
                {"model":"m","max_tokens":0,"messages":[{"role":"user","content":"hi"}]}
                """))).isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.status).isEqualTo(400));
        assertThatThrownBy(() -> ChatRequest.from((ObjectNode) json.readTree("""
                {"model":"m","max_tokens":300000,"messages":[{"role":"user","content":"hi"}]}
                """))).isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.status).isEqualTo(400));
    }

    @Test
    void invalidAnthropicToolResponseFailsOverAndSettlesOnlyTheBackup() throws Exception {
        var json = new ObjectMapper();
        var primary = channel(1, "primary");
        var backup = channel(2, "backup");
        var router = mock(ChannelRouter.class);
        var primaryBreaker = new CircuitBreaker(1, Duration.ofSeconds(30), System::nanoTime);
        var backupBreaker = new CircuitBreaker(1, Duration.ofSeconds(30), System::nanoTime);
        when(router.candidates("mock")).thenReturn(List.of(primary, backup));
        when(router.canRoute(any())).thenReturn(true);
        when(router.next(any())).thenReturn(new ChannelRouter.Attempt(primary, primaryBreaker, primaryBreaker.acquire()),
                new ChannelRouter.Attempt(backup, backupBreaker, backupBreaker.acquire()));
        var http = new OkHttpClient.Builder().addInterceptor(chain -> {
            String body = "primary".equals(chain.request().url().host()) ? """
                    {"choices":[{"message":{"tool_calls":[{"id":"t","function":{"name":"Read","arguments":"{"}}]},
                     "finish_reason":"tool_calls"}],"usage":{"prompt_tokens":90,"completion_tokens":9}}
                    """ : """
                    {"choices":[{"message":{"content":"backup"},"finish_reason":"stop"}],
                     "usage":{"prompt_tokens":2,"completion_tokens":3}}
                    """;
            return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body(ResponseBody.create(body, MediaType.get("application/json"))).build();
        }).build();
        var limiter = mock(SlidingWindowLimiter.class);
        when(limiter.allow(2, 60, "test")).thenReturn(true);
        var audit = mock(AuditRelay.class);
        when(audit.settle(any())).thenAnswer(call -> call.<AuditEvent>getArgument(0).costMicros());
        var proxy = new ChatProxy(router, mock(ChannelSecrets.class), limiter, mock(QuotaService.class),
                defaultPricing(), audit, http, json, immediateExecutor(), mock(ThreadPoolTaskScheduler.class));
        var input = (ObjectNode) json.readTree("""
                {"model":"mock","max_tokens":8,"messages":[{"role":"user","content":"hi"}]}
                """);
        var key = new KeyIdentity(2, 1, "mock", 60, 100, 0, 1, 100, 0, 1, null);

        var result = (ResponseEntity<?>) proxy.forwardAnthropic(key, AnthropicRequest.from(input), "test").getResult();
        assertThat(result.getStatusCode().value()).isEqualTo(200);
        assertThat(json.readTree((String) result.getBody()).at("/content/0/text").asText()).isEqualTo("backup");
        assertThat(primaryBreaker.snapshot().state()).isEqualTo(CircuitBreaker.State.OPEN);
        var captured = ArgumentCaptor.forClass(AuditEvent.class);
        verify(audit).settle(captured.capture());
        assertThat(captured.getValue().channelId()).isEqualTo(2L);
        assertThat(captured.getValue().costMicros()).isEqualTo(5L);
    }

    private static ModelPricingService defaultPricing() {
        var pricing = mock(ModelPricingService.class);
        when(pricing.rateFor(anyString())).thenReturn(ModelPricingService.DEFAULT_RATE);
        return pricing;
    }

    private static ThreadPoolTaskExecutor immediateExecutor() {
        var io = mock(ThreadPoolTaskExecutor.class);
        doAnswer(call -> {
            call.<Runnable>getArgument(0).run();
            return null;
        }).when(io).execute(any(Runnable.class));
        return io;
    }

    private static UpstreamChannel channel(long id, String host) {
        var channel = new UpstreamChannel();
        channel.id = id;
        channel.provider = "OpenAI";
        channel.baseUrl = "http://" + host + "/v1";
        return channel;
    }
}
