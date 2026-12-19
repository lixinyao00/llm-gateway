package dev.llmgateway;

import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rabbitmq.client.Channel;
import com.sun.net.httpserver.HttpServer;
import dev.llmgateway.auth.KeyAuthenticator;
import dev.llmgateway.billing.AuditConsumer;
import dev.llmgateway.billing.AuditEvent;
import dev.llmgateway.gateway.ChannelRouter;
import dev.llmgateway.mapper.ApiCallLogMapper;
import dev.llmgateway.mapper.QuotaLedgerMapper;
import dev.llmgateway.mapper.SysUserMapper;
import dev.llmgateway.mapper.UpstreamChannelMapper;
import dev.llmgateway.mapper.VirtualApiKeyMapper;
import dev.llmgateway.model.VirtualApiKey;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.time.Duration;
import java.time.Instant;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ConsoleAndAuditTest {
    private static final String PASSWORD = UUID.randomUUID().toString();
    private static final String JWT_SECRET = UUID.randomUUID().toString();

    @DynamicPropertySource
    static void settings(DynamicPropertyRegistry config) {
        config.add("app.jwt-secret", () -> JWT_SECRET);
        config.add("app.admin-password", () -> PASSWORD);
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired AuditConsumer consumer;
    @Autowired SysUserMapper users;
    @Autowired VirtualApiKeyMapper keyRows;
    @Autowired ApiCallLogMapper logs;
    @Autowired QuotaLedgerMapper ledger;
    @Autowired UpstreamChannelMapper channels;
    @Autowired ChannelRouter router;
    @MockitoBean StringRedisTemplate redis;

    private Map<String, String> cache;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void redisCache() {
        cache = new ConcurrentHashMap<>();
        var strings = (ValueOperations<String, String>) mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(strings);
        when(redis.opsForHash()).thenReturn(mock(HashOperations.class));
        when(strings.get(anyString())).thenAnswer(call -> cache.get(call.getArgument(0)));
        when(strings.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenAnswer(call ->
                cache.putIfAbsent(call.getArgument(0), call.getArgument(1)) == null);
        when(redis.execute(any(RedisScript.class), anyList(), anyString(), anyString(), anyString()))
                .thenAnswer(call -> {
                    List<String> names = call.getArgument(1);
                    return cache.replace(names.get(0), call.getArgument(2), call.getArgument(3)) ? 1L : 0L;
                });
        when(redis.execute(any(RedisScript.class), anyList(), anyString())).thenAnswer(call -> {
            RedisScript<Long> script = call.getArgument(0);
            List<String> names = call.getArgument(1);
            String marker = call.getArgument(2);
            if (script.getScriptAsString().contains("redis.call('SET'")) {
                names.forEach(name -> cache.put(name, marker));
            } else {
                names.forEach(name -> cache.remove(name, marker));
            }
            return (long) names.size();
        });
        when(redis.execute(any(RedisScript.class), anyList(), eq("install"), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(1L);
    }

    @Test
    void registrationLoginAndRole() throws Exception {
        String username = username();
        mvc.perform(body(post("/api/auth/register"), Map.of("username", username, "password", "short")))
                .andExpect(status().isBadRequest());
        var credentials = Map.of("username", username, "password", PASSWORD);
        var user = call(body(post("/api/auth/register"), credentials), 201);
        assertThat(user.get("role").asText()).isEqualTo("USER");
        assertThat(user.get("remainingMicros").asLong()).isPositive();
        assertThat(user.has("passwordHash")).isFalse();
        assertThat(users.selectById(user.get("id").asLong()).passwordHash).startsWith("$2a$");
        mvc.perform(body(post("/api/auth/register"), credentials)).andExpect(status().isConflict());
        mvc.perform(body(post("/api/auth/login"), Map.of("username", username, "password", PASSWORD + "x")))
                .andExpect(status().isUnauthorized());

        String token = login(username);
        mvc.perform(bearer(get("/api/auth/me"), token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.username").value(username));
        mvc.perform(bearer(get("/api/admin/users"), token)).andExpect(status().isForbidden());
        mvc.perform(get("/api/keys")).andExpect(status().isUnauthorized());
    }

    @Test
    void keyOwnershipAndCacheInvalidation() throws Exception {
        var owner = newUser();
        var outsider = newUser();
        var issued = issue(owner.token);
        long id = issued.get("id").asLong();
        String raw = issued.get("apiKey").asText();
        assertThat(keyRows.selectById(id).keyHash).isEqualTo(KeyAuthenticator.hash(raw));
        String cacheKey = "gw:auth:" + KeyAuthenticator.hash(raw);

        mvc.perform(bearer(get("/v1/models"), raw)).andExpect(status().isOk());
        assertThat(cache).containsKey(cacheKey);
        mvc.perform(bearer(post("/api/keys/{id}/revoke", id), outsider.token)).andExpect(status().isForbidden());
        mvc.perform(bearer(get("/api/keys").param("userId", Long.toString(owner.id)), outsider.token))
                .andExpect(status().isForbidden());
        mvc.perform(bearer(get("/api/keys"), outsider.token)).andExpect(jsonPath("$.length()").value(0));

        mvc.perform(body(bearer(put("/api/keys/{id}", id), owner.token), Map.of("rpmLimit", 20)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.rpmLimit").value(20));
        assertThat(cache).doesNotContainKey(cacheKey);
        mvc.perform(bearer(get("/v1/models"), raw)).andExpect(status().isOk());
        mvc.perform(bearer(post("/api/keys/{id}/revoke", id), owner.token)).andExpect(status().isOk());
        assertThat(cache).doesNotContainKey(cacheKey);
        mvc.perform(bearer(get("/v1/models"), raw)).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("invalid_api_key"));
        assertThat(cache).containsEntry(cacheKey, "-");
        verify(redis, atLeastOnce()).execute(any(RedisScript.class), eq(List.of(cacheKey)), anyString(), eq("-"), eq("10"));
    }

    @Test
    void adminMaskAndUserDisable() throws Exception {
        String admin = login("admin");
        String secret = UUID.randomUUID().toString();
        JsonNode channel = call(body(bearer(post("/api/admin/channels"), admin), Map.of(
                "name", "test", "provider", "Ollama", "baseUrl", "http://127.0.0.1:11434", "apiKey", secret,
                "models", "ollama", "weight", 1)), 201);
        assertThat(channel.get("apiKey").asText()).isEqualTo("••••••••");
        assertThat(channels.selectById(channel.get("id").asLong()).apiKey).doesNotContain(secret);
        var user = newUser();
        var key = issue(user.token).get("apiKey").asText();
        mvc.perform(bearer(get("/v1/models"), key)).andExpect(status().isOk());
        mvc.perform(body(bearer(put("/api/admin/users/{id}/status", user.id), admin), Map.of("status", "DISABLED")))
                .andExpect(status().isOk());
        mvc.perform(bearer(get("/v1/models"), key)).andExpect(status().isUnauthorized());
        mvc.perform(bearer(get("/api/auth/me"), user.token)).andExpect(status().isUnauthorized());
    }

    @Test
    void upstreamCredentialStaysBoundToItsOriginUnlessExplicitlyChanged() throws Exception {
        String admin = login("admin");
        var input = new HashMap<String, Object>(Map.of("name", "origin", "provider", "Mock",
                "baseUrl", "https://previous.example/v1", "models", "mock", "weight", 1));
        var open = call(body(bearer(post("/api/admin/channels"), admin), input), 201);
        assertThat(open.get("apiKey").isNull()).isTrue();
        input.put("apiKey", UUID.randomUUID().toString());
        long id = call(body(bearer(post("/api/admin/channels"), admin), input), 201).get("id").asLong();
        String encrypted = channels.selectById(id).apiKey;
        input.put("apiKey", "");
        input.put("baseUrl", "https://previous.example:443/new/v1");
        mvc.perform(body(bearer(put("/api/admin/channels/{id}", id), admin), input)).andExpect(status().isOk());
        assertThat(channels.selectById(id).apiKey).isEqualTo(encrypted);

        for (String origin : List.of("https://next.example/v1", "https://previous.example:8443/v1",
                "http://previous.example/v1")) {
            input.put("baseUrl", origin);
            mvc.perform(body(bearer(put("/api/admin/channels/{id}", id), admin), input))
                    .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("channel_key_required"));
        }
        assertThat(channels.selectById(id).baseUrl).isEqualTo("https://previous.example/new/v1");
        assertThat(channels.selectById(id).apiKey).isEqualTo(encrypted);

        input.put("apiKey", UUID.randomUUID().toString());
        mvc.perform(body(bearer(put("/api/admin/channels/{id}", id), admin), input))
                .andExpect(status().isOk()).andExpect(jsonPath("$.apiKey").value("••••••••"));
        assertThat(channels.selectById(id).apiKey).isNotEqualTo(encrypted);
        input.put("clearApiKey", true);
        mvc.perform(body(bearer(put("/api/admin/channels/{id}", id), admin), input))
                .andExpect(status().isBadRequest());
        input.remove("apiKey");
        input.put("baseUrl", "http://local-mock.example/v1");
        mvc.perform(body(bearer(put("/api/admin/channels/{id}", id), admin), input)).andExpect(status().isOk());
        assertThat(channels.selectById(id).apiKey).isNull();
    }

    @Test
    void issuingKeyWithoutRpmUsesDefault() throws Exception {
        var user = newUser();
        long id = call(body(bearer(post("/api/keys"), user.token), Map.of("keyName", "defaults")), 201)
                .get("id").asLong();
        assertThat(keyRows.selectById(id).rpmLimit).isEqualTo(60);
    }

    @Test
    void modelDirectoryDescribesAvailabilityAndNewKeysValidateModelIds() throws Exception {
        String admin = login("admin");
        var user = newUser();
        channel(admin, "catalog-active,catalog-shared", "ENABLED");
        long offline = channel(admin, "catalog-offline,catalog-shared", "DISABLED");
        long open = channel(admin, "catalog-open", "ENABLED");
        var breaker = router.breaker(open);
        for (int failure = 0; failure < 3; failure++) {
            breaker.failure(breaker.acquire());
        }
        var me = call(bearer(get("/api/auth/me"), user.token), 200);
        assertThat(me.path("gateway").path("basePath").asText()).isEqualTo("/v1");
        assertThat(me.path("gateway").path("tokenPriceMicros").asInt()).isEqualTo(1);
        var statuses = new HashMap<String, String>();
        me.path("gateway").path("models").forEach(model -> statuses.put(model.path("id").asText(), model.path("status").asText()));
        assertThat(statuses).containsEntry("catalog-active", "AVAILABLE").containsEntry("catalog-shared", "AVAILABLE")
                .containsEntry("catalog-open", "UNAVAILABLE").containsEntry("catalog-offline", "DISABLED");
        assertThat(me.toString()).doesNotContain("mock.test", "apiKey");
        var channelHealth = call(bearer(get("/api/admin/health/channels"), admin), 200);
        assertThat(itemById(channelHealth, offline).path("enabled").asBoolean(true)).isFalse();

        mvc.perform(body(bearer(post("/api/keys"), user.token), Map.of("keyName", "typo", "allowedModels", "catalog-typo")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("unknown_allowed_models"));
        var key = call(body(bearer(post("/api/keys"), user.token), Map.of("keyName", "known",
                "allowedModels", "catalog-active，catalog-offline")), 201);
        assertThat(keyRows.selectById(key.path("id").asLong()).allowedModels).isEqualTo("catalog-active,catalog-offline");
        var available = call(bearer(get("/v1/models"), key.path("apiKey").asText()), 200).path("data");
        assertThat(available.size()).isEqualTo(1);
        assertThat(available.get(0).path("id").asText()).isEqualTo("catalog-active");
    }

    @Test
    void anthropicDiscoveryAndTokenCountUseTheSameCredentialsAndModelGrants() throws Exception {
        String admin = login("admin");
        var user = newUser();
        channel(admin, "anthropic-a,anthropic-b,anthropic-private", "ENABLED");
        String raw = call(body(bearer(post("/api/keys"), user.token), Map.of(
                "keyName", "claude code", "allowedModels", "anthropic-a,anthropic-b")), 201).path("apiKey").asText();
        when(redis.execute(any(RedisScript.class), anyList(), eq("60"), anyString())).thenReturn(1L);

        mvc.perform(get("/anthropic/v1/models").header("x-api-key", raw).param("limit", "1"))
                .andExpect(status().isOk()).andExpect(header().exists("request-id"))
                .andExpect(jsonPath("$.data[0].id").value("anthropic-a"))
                .andExpect(jsonPath("$.has_more").value(true));
        mvc.perform(bearer(get("/anthropic/v1/models").param("after_id", "anthropic-a"), raw))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].id").value("anthropic-b"))
                .andExpect(jsonPath("$.has_more").value(false));

        var messages = List.of(Map.of("role", "user", "content", "hello"));
        var count = call(body(post("/anthropic/v1/messages/count_tokens").header("x-api-key", raw),
                Map.of("model", "anthropic-a", "messages", messages)), 200);
        assertThat(count.path("input_tokens").asInt()).isPositive();
        mvc.perform(body(bearer(post("/anthropic/v1/messages/count_tokens"), raw),
                        Map.of("model", "anthropic-private", "messages", messages)))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.error.type").value("permission_error"));
        var unauthenticated = call(body(post("/anthropic/v1/messages"),
                Map.of("model", "anthropic-a", "max_tokens", 16, "messages", messages)), 401);
        assertThat(unauthenticated.path("type").asText()).isEqualTo("error");
        assertThat(unauthenticated.path("error").path("type").asText()).isEqualTo("authentication_error");
        assertThat(unauthenticated.path("request_id").asText()).isNotBlank();
        mvc.perform(post("/anthropic/v1/messages/count_tokens").header("x-api-key", raw)
                        .contentType("application/json").content(" ".repeat(1_048_576) + "{}"))
                .andExpect(status().isPayloadTooLarge()).andExpect(jsonPath("$.error.type").value("request_too_large"));
        assertThat(logs.totals(user.id, null, null).callCount).isZero();
    }

    @Test
    void anthropicMessagesTranslateUpstreamAndSettleSharedUsage() throws Exception {
        var upstream = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var forwarded = new AtomicReference<JsonNode>();
        upstream.createContext("/v1/chat/completions", request -> {
            try (request) {
                forwarded.set(json.readTree(request.getRequestBody()));
                byte[] reply = """
                        {"choices":[{"message":{"content":"你好"},"finish_reason":"stop"}],
                         "usage":{"prompt_tokens":10,"completion_tokens":3,"prompt_tokens_details":{"cached_tokens":4}}}
                        """.getBytes(StandardCharsets.UTF_8);
                request.getResponseHeaders().set("Content-Type", "application/json");
                request.sendResponseHeaders(200, reply.length);
                request.getResponseBody().write(reply);
            }
        });
        upstream.start();
        try {
            String admin = login("admin");
            String model = "deepseek-anthropic-test";
            call(body(bearer(post("/api/admin/channels"), admin), Map.of("name", model, "provider", "DeepSeek",
                    "baseUrl", "http://127.0.0.1:" + upstream.getAddress().getPort() + "/v1",
                    "models", model, "weight", 1)), 201);
            var user = newUser();
            String raw = issue(user.token).path("apiKey").asText();
            when(redis.execute(any(RedisScript.class), anyList(), eq("60"), anyString())).thenReturn(1L);
            when(redis.execute(any(RedisScript.class), anyList(), anyString(), anyString(), anyString(), anyString(),
                    anyString(), anyString(), anyString(), anyString(), anyString(), anyString())).thenReturn(1L);
            var audit = new AtomicReference<AuditEvent>();
            when(redis.execute(any(RedisScript.class), anyList(), anyString(), contains("costMicros"), anyString()))
                    .thenAnswer(invocation -> {
                        var event = json.readValue(invocation.<String>getArgument(3), AuditEvent.class);
                        audit.set(event);
                        return event.costMicros();
                    });

            var queued = mvc.perform(body(bearer(post("/anthropic/v1/messages"), raw), Map.of("model", model,
                            "max_tokens", 128, "system", "brief", "messages", List.of(Map.of("role", "user", "content", "hello")))))
                    .andExpect(request().asyncStarted()).andReturn();
            mvc.perform(asyncDispatch(queued)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.type").value("message"))
                    .andExpect(jsonPath("$.content[0].text").value("你好"))
                    .andExpect(jsonPath("$.usage.input_tokens").value(6))
                    .andExpect(jsonPath("$.usage.cache_read_input_tokens").value(4))
                    .andExpect(jsonPath("$.usage.output_tokens").value(3));
            assertThat(forwarded.get().at("/messages/0/role").asText()).isEqualTo("system");
            assertThat(forwarded.get().at("/thinking/type").asText()).isEqualTo("disabled");
            assertThat(audit.get().model()).isEqualTo(model);
            assertThat(audit.get().promptTokens()).isEqualTo(10);
            assertThat(audit.get().cachedTokens()).isEqualTo(4);
            assertThat(audit.get().costMicros()).isEqualTo(13);
        } finally {
            upstream.stop(0);
        }
    }

    @Test
    void expiredKeysAreDistinguishedAndOnlyUsableKeysBlockAnAccountReduction() throws Exception {
        String admin = login("admin");
        var user = newUser();
        String past = "2020-01-01T00:00:00Z";
        mvc.perform(body(bearer(post("/api/keys"), user.token), Map.of("keyName", "expires", "expiresAt", past)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("invalid_expiration"));
        var expired = call(body(bearer(post("/api/keys"), user.token), Map.of("keyName", "will expire")), 201);
        long expiredId = expired.path("id").asLong();
        keyRows.update(null, new UpdateWrapper<VirtualApiKey>().eq("id", expiredId).set("expires_at", Instant.parse(past)));
        var revoked = call(body(bearer(post("/api/keys"), user.token), Map.of("keyName", "active")), 201);
        long revokedId = revoked.path("id").asLong();
        mvc.perform(body(bearer(put("/api/admin/users/{id}/quota", user.id), admin), Map.of("quotaLimitMicros", 500)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("key_limits_exceed_account"))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("#" + revokedId)));
        mvc.perform(bearer(post("/api/keys/{id}/revoke", revokedId), user.token)).andExpect(status().isOk());
        mvc.perform(body(bearer(put("/api/admin/users/{id}/quota", user.id), admin), Map.of("quotaLimitMicros", 500)))
                .andExpect(status().isOk());
        var userKeys = call(bearer(get("/api/keys"), user.token), 200);
        assertThat(itemById(userKeys, expiredId).path("effectiveStatus").asText()).isEqualTo("EXPIRED");
        mvc.perform(bearer(get("/v1/models"), expired.path("apiKey").asText())).andExpect(status().isUnauthorized());
        mvc.perform(body(bearer(put("/api/keys/{id}", expiredId), user.token), json.createObjectNode().putNull("expiresAt")))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("key_above_account_quota"));
    }

    private long channel(String admin, String models, String status) throws Exception {
        return call(body(bearer(post("/api/admin/channels"), admin), Map.of("name", models, "provider", "Mock",
                "baseUrl", "http://mock.test/v1", "models", models, "weight", 1, "status", status)), 201)
                .path("id").asLong();
    }

    private static JsonNode itemById(JsonNode items, long id) {
        for (var item : items) {
            if (item.path("id").asLong() == id) return item;
        }
        throw new AssertionError("Missing item " + id);
    }

    @Test
    void consoleEntryMustRevalidateAfterAnUpgrade() throws Exception {
        mvc.perform(get("/login")).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-cache"))
                .andExpect(forwardedUrl("/index.html"));
    }

    @Test
    void manualAckAndIdempotentAuditWithTransactionRollback() throws Exception {
        var owner = newUser();
        var outsider = newUser();
        long keyId = issue(owner.token).get("id").asLong();
        String requestId = UUID.randomUUID().toString();
        var event = new AuditEvent(requestId, owner.id, keyId, null, "mock", 4, 0, 6, 10,
                15, 200, false, null, Instant.now());
        Channel delivery = mock(Channel.class);
        var props = new MessageProperties();
        props.setDeliveryTag(1);
        var message = new Message(json.writeValueAsBytes(event), props);
        consumer.receive(message, delivery);
        consumer.receive(message, delivery);
        verify(delivery, times(2)).basicAck(1, false);
        assertThat(users.selectById(owner.id).quotaUsedMicros).isEqualTo(10);
        assertThat(keyRows.selectById(keyId).quotaUsedMicros).isEqualTo(10);
        assertThat(logs.totals(owner.id, keyId, null).callCount).isEqualTo(1);
        assertThat(ledger.selectList(null)).filteredOn(row -> requestId.equals(row.requestId)).hasSize(1);
        mvc.perform(bearer(get("/api/logs").param("keyId", Long.toString(keyId)), outsider.token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(0));

        var oversized = new AuditEvent(UUID.randomUUID().toString(), owner.id, keyId, null,
                "mock", 400, 0, 600, 1000, 10, 200, false, null, Instant.now());
        assertThatThrownBy(() -> consumer.receive(new Message(json.writeValueAsBytes(oversized), props), delivery))
                .isInstanceOf(IllegalStateException.class);
        verifyNoMoreInteractions(delivery);
        assertThat(users.selectById(owner.id).quotaUsedMicros).isEqualTo(10);
        assertThat(logs.totals(owner.id, keyId, null).callCount).isEqualTo(1);
    }

    @Test
    void adminManagesModelPricingAndPerModelUsageBreakdown() throws Exception {
        String admin = login("admin");
        var user = newUser();
        var other = newUser();
        String slashed = "deepseek-ai/deepseek-v3:pro";
        String freeModel = "ollama/qwen:0";
        channel(admin, slashed + "," + freeModel, "ENABLED");

        // Regular user cannot manage model pricing
        mvc.perform(bearer(get("/api/admin/pricing"), user.token)).andExpect(status().isForbidden());
        mvc.perform(body(bearer(put("/api/admin/pricing"), user.token), Map.of(
                "model", slashed,
                "inputMicrosPerMillion", 2_000_000L,
                "cachedInputMicrosPerMillion", 200_000L,
                "outputMicrosPerMillion", 8_000_000L))).andExpect(status().isForbidden());
        mvc.perform(bearer(delete("/api/admin/pricing").param("model", slashed), user.token))
                .andExpect(status().isForbidden());

        // Reject negative / oversized prices
        mvc.perform(body(bearer(put("/api/admin/pricing"), admin), Map.of(
                "model", slashed,
                "inputMicrosPerMillion", -1L,
                "cachedInputMicrosPerMillion", 0L,
                "outputMicrosPerMillion", 10L))).andExpect(status().isBadRequest());
        mvc.perform(body(bearer(put("/api/admin/pricing"), admin), Map.of(
                "model", slashed,
                "inputMicrosPerMillion", 1_000_000_000_001L,
                "cachedInputMicrosPerMillion", 0L,
                "outputMicrosPerMillion", 10L))).andExpect(status().isBadRequest());

        // Initial catalog lists default pricing
        var initial = call(bearer(get("/api/admin/pricing"), admin), 200);
        JsonNode initialSlashed = null;
        for (var item : initial) {
            if (slashed.equals(item.path("model").asText())) initialSlashed = item;
        }
        assertThat(initialSlashed).isNotNull();
        assertThat(initialSlashed.path("custom").asBoolean()).isFalse();
        assertThat(initialSlashed.path("inCatalog").asBoolean()).isTrue();
        assertThat(initialSlashed.path("inputMicrosPerMillion").asLong()).isEqualTo(1_000_000L);

        // Save custom rates (model with / and :) and free model
        call(body(bearer(put("/api/admin/pricing"), admin), Map.of(
                "model", slashed,
                "inputMicrosPerMillion", 2_000_000L,
                "cachedInputMicrosPerMillion", 200_000L,
                "outputMicrosPerMillion", 8_000_000L)), 200);
        call(body(bearer(put("/api/admin/pricing"), admin), Map.of(
                "model", freeModel,
                "inputMicrosPerMillion", 0L,
                "cachedInputMicrosPerMillion", 0L,
                "outputMicrosPerMillion", 0L)), 200);

        // Ordinary user sees transparent per-model pricing without leaking upstream credentials or URLs
        var me = call(bearer(get("/api/auth/me"), user.token), 200);
        assertThat(me.toString()).doesNotContain("mock.test", "apiKey");
        JsonNode userSlashed = null;
        JsonNode userFree = null;
        for (var m : me.path("gateway").path("models")) {
            if (slashed.equals(m.path("id").asText())) userSlashed = m;
            if (freeModel.equals(m.path("id").asText())) userFree = m;
        }
        assertThat(userSlashed).isNotNull();
        assertThat(userSlashed.path("customPricing").asBoolean()).isTrue();
        assertThat(userSlashed.path("inputMicrosPerMillion").asLong()).isEqualTo(2_000_000L);
        assertThat(userSlashed.path("cachedInputMicrosPerMillion").asLong()).isEqualTo(200_000L);
        assertThat(userSlashed.path("outputMicrosPerMillion").asLong()).isEqualTo(8_000_000L);
        assertThat(userFree).isNotNull();
        assertThat(userFree.path("outputMicrosPerMillion").asLong()).isZero();

        // Persist audit logs with cached_tokens and verify per-model breakdown & user isolation
        long userKey = issue(user.token).get("id").asLong();
        long otherKey = issue(other.token).get("id").asLong();
        Channel delivery = mock(Channel.class);
        var props = new MessageProperties();
        props.setDeliveryTag(1);
        consumer.receive(new Message(json.writeValueAsBytes(new AuditEvent(
                UUID.randomUUID().toString(), user.id, userKey, null, slashed,
                100, 60, 20, 4, 30, 200, false, null, Instant.now())), props), delivery);
        consumer.receive(new Message(json.writeValueAsBytes(new AuditEvent(
                UUID.randomUUID().toString(), user.id, userKey, null, freeModel,
                50, 10, 25, 0, 12, 200, true, null, Instant.now())), props), delivery);
        consumer.receive(new Message(json.writeValueAsBytes(new AuditEvent(
                UUID.randomUUID().toString(), other.id, otherKey, null, slashed,
                999, 500, 100, 9, 40, 200, false, null, Instant.now())), props), delivery);

        var overview = call(bearer(get("/api/stats/overview"), user.token), 200);
        assertThat(overview.path("callCount").asLong()).isEqualTo(2);
        assertThat(overview.path("totalCachedTokens").asLong()).isEqualTo(70);
        assertThat(overview.path("totalCostMicros").asLong()).isEqualTo(4);
        assertThat(overview.path("byModel")).hasSize(2);
        assertThat(overview.path("byModel").get(0).path("model").asText()).isEqualTo(slashed);
        assertThat(overview.path("byModel").get(0).path("cachedTokens").asLong()).isEqualTo(60);
        assertThat(overview.path("byModel").get(0).path("costMicros").asLong()).isEqualTo(4);
        assertThat(overview.path("byModel").get(1).path("model").asText()).isEqualTo(freeModel);
        assertThat(overview.path("byModel").get(1).path("cachedTokens").asLong()).isEqualTo(10);
        assertThat(overview.path("byModel").get(1).path("costMicros").asLong()).isZero();

        // Delete custom pricing using query parameter (supports / and :)
        mvc.perform(bearer(delete("/api/admin/pricing").param("model", slashed), admin))
                .andExpect(status().isNoContent());
        var afterDelete = call(bearer(get("/api/admin/pricing"), admin), 200);
        for (var item : afterDelete) {
            if (slashed.equals(item.path("model").asText())) {
                assertThat(item.path("custom").asBoolean()).isFalse();
                assertThat(item.path("inputMicrosPerMillion").asLong()).isEqualTo(1_000_000L);
            }
        }
    }

    private User newUser() throws Exception {
        String username = username();
        long id = call(body(post("/api/auth/register"), Map.of("username", username, "password", PASSWORD)), 201)
                .get("id").asLong();
        return new User(id, login(username));
    }

    private JsonNode issue(String token) throws Exception {
        return call(body(bearer(post("/api/keys"), token),
                Map.of("keyName", "test", "rpmLimit", 60, "quotaLimitMicros", 100)), 201);
    }

    private String login(String username) throws Exception {
        return call(body(post("/api/auth/login"), Map.of("username", username, "password", PASSWORD)), 200)
                .get("token").asText();
    }

    private JsonNode call(MockHttpServletRequestBuilder request, int code) throws Exception {
        return json.readTree(mvc.perform(request).andExpect(status().is(code)).andReturn()
                .getResponse().getContentAsByteArray());
    }

    private MockHttpServletRequestBuilder body(MockHttpServletRequestBuilder request, Object data) throws Exception {
        return request.contentType("application/json").content(json.writeValueAsBytes(data));
    }

    private static MockHttpServletRequestBuilder bearer(MockHttpServletRequestBuilder request, String token) {
        return request.header("Authorization", "Bearer " + token);
    }

    private static String username() {
        return "user-" + UUID.randomUUID().toString().substring(0, 12);
    }

    private record User(long id, String token) {}
}
