package dev.llmgateway.billing;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.llmgateway.auth.KeyIdentity;
import dev.llmgateway.config.ApiException;
import dev.llmgateway.config.AppProperties;
import dev.llmgateway.config.RedisScripts;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;

@Service
public class QuotaService {
    private static final String PENDING = "gw:quota:pending";
    private static final String DEADLINES = "gw:quota:deadlines";
    private static final String OUTBOX = "gw:audit:outbox";
    private static final String READY = "gw:audit:ready";
    private static final DefaultRedisScript<Long> RESERVE = RedisScripts.load("reserve");
    private static final DefaultRedisScript<Long> SETTLE = RedisScripts.load("settle");
    private static final DefaultRedisScript<Long> REMOVE = new DefaultRedisScript<>("""
            redis.call('HDEL', KEYS[1], ARGV[1])
            return redis.call('ZREM', KEYS[2], ARGV[1])
            """, Long.class);

    private final StringRedisTemplate redis;
    private final ObjectMapper json;
    private final boolean baseline;

    public QuotaService(StringRedisTemplate redis, ObjectMapper json, AppProperties settings) {
        this.redis = redis;
        this.json = json;
        baseline = settings.baseline();
    }

    public void reserve(KeyIdentity identity, AuditEvent recovery) {
        try {
            Long result = redis.execute(RESERVE,
                    List.of(QuotaAccounts.user(identity.userId()), QuotaAccounts.key(identity.keyId()), PENDING, DEADLINES),
                    recovery.requestId(), number(recovery.costMicros()), number(identity.userUsed()),
                    number(identity.userLimit()), number(identity.userVersion()), number(identity.keyUsed()),
                    number(identity.keyLimit()), number(identity.keyVersion()), encode(recovery), number(Instant.now().plusSeconds(300).toEpochMilli()));
            if (!Long.valueOf(1).equals(result)) {
                throw new ApiException(429, "insufficient_quota", "User or API key quota cannot cover the estimated "
                        + recovery.costMicros() + " micros. Reduce max_tokens or max_completion_tokens, or increase quota.");
            }
        } catch (DataAccessException unavailable) {
            throw ApiException.unavailable("Quota service temporarily unavailable");
        }
    }

    public long settle(AuditEvent event) {
        long readyAt = Instant.now().plusSeconds(baseline ? 30 : 0).toEpochMilli();
        Long result = redis.execute(SETTLE, List.of(QuotaAccounts.user(event.userId()),
                        QuotaAccounts.key(event.keyId()), PENDING, DEADLINES, OUTBOX, READY,
                        "gw:quota:receipt:" + event.requestId()),
                event.requestId(), encode(event), number(readyAt));
        if (result == null || result < 0) {
            throw ApiException.unavailable("Quota reservation expired");
        }
        return result;
    }

    public List<String> ready() {
        return due(READY);
    }

    public AuditEvent outbox(String id) {
        return read(OUTBOX, id);
    }

    public void delivered(String id) {
        redis.execute(REMOVE, List.of(OUTBOX, READY), id);
    }

    public void recoverExpired() {
        for (String id : due(DEADLINES)) {
            AuditEvent event = read(PENDING, id);
            if (event != null) {
                settle(event);
            }
        }
    }

    private List<String> due(String index) {
        var ids = redis.opsForZSet().rangeByScore(index, 0, System.currentTimeMillis(), 0, 128);
        return ids == null ? List.of() : List.copyOf(ids);
    }

    private AuditEvent read(String key, String id) {
        Object value = redis.opsForHash().get(key, id);
        if (value == null) {
            return null;
        }
        try {
            return json.readValue(value.toString(), AuditEvent.class);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("Invalid persisted audit event", failure);
        }
    }

    private String encode(AuditEvent event) {
        try {
            return json.writeValueAsString(event);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("Cannot serialize audit event", failure);
        }
    }

    private static String number(long value) {
        return Long.toString(value);
    }
}
