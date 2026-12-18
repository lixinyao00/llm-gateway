package dev.llmgateway.gateway;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.llmgateway.auth.KeyIdentity;
import dev.llmgateway.billing.AuditEvent;
import dev.llmgateway.billing.AuditRelay;
import dev.llmgateway.billing.QuotaService;
import dev.llmgateway.model.UpstreamChannel;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.ResponseEntity;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class SseFailoverTest {
    @Test
    void invalidFirstFrameFailsOverWithoutChargingThePrimary() throws Exception {
        var json = new ObjectMapper();
        var primary = channel(1, "primary");
        var backup = channel(2, "backup");
        var router = mock(ChannelRouter.class);
        var breaker = new CircuitBreaker(1, Duration.ofSeconds(30), System::nanoTime);
        var backupBreaker = new CircuitBreaker(1, Duration.ofSeconds(30), System::nanoTime);
        when(router.candidates("mock")).thenReturn(List.of(primary, backup));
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
        var io = mock(ThreadPoolTaskExecutor.class);
        doAnswer(call -> {
            call.<Runnable>getArgument(0).run();
            return null;
        }).when(io).execute(any(Runnable.class));
        var limiter = mock(SlidingWindowLimiter.class);
        when(limiter.allow(2, 60, "test")).thenReturn(true);
        var audit = mock(AuditRelay.class);
        when(audit.settle(any())).thenAnswer(call -> call.<AuditEvent>getArgument(0).costMicros());
        var proxy = new ChatProxy(router, mock(ChannelSecrets.class), limiter, mock(QuotaService.class),
                audit, http, json, io, mock(ThreadPoolTaskScheduler.class));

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

    private static UpstreamChannel channel(long id, String host) {
        var channel = new UpstreamChannel();
        channel.id = id;
        channel.provider = "OpenAI";
        channel.baseUrl = "http://" + host + "/v1";
        return channel;
    }
}
