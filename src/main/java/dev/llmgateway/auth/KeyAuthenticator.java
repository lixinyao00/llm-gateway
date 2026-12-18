package dev.llmgateway.auth;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.llmgateway.config.ApiException;
import dev.llmgateway.config.AppProperties;
import dev.llmgateway.mapper.SysUserMapper;
import dev.llmgateway.mapper.VirtualApiKeyMapper;
import dev.llmgateway.model.VirtualApiKey;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

@Component
public class KeyAuthenticator {
    private static final Logger log = LoggerFactory.getLogger(KeyAuthenticator.class);
    private static final Pattern KEY_FORM = Pattern.compile("sk-gw-[a-zA-Z0-9_-]{43}");
    private static final DefaultRedisScript<Long> BLOCK_FILL = new DefaultRedisScript<>("""
            for _, key in ipairs(KEYS) do
                redis.call('SET', key, ARGV[1], 'EX', 30)
            end
            return #KEYS
            """, Long.class);
    private static final DefaultRedisScript<Long> CLEAR_BLOCK = new DefaultRedisScript<>("""
            for _, key in ipairs(KEYS) do
                if redis.call('GET', key) == ARGV[1] then
                    redis.call('DEL', key)
                end
            end
            return #KEYS
            """, Long.class);
    private static final DefaultRedisScript<Long> FILL = new DefaultRedisScript<>("""
            if redis.call('GET', KEYS[1]) == ARGV[1] then
                redis.call('SET', KEYS[1], ARGV[2], 'EX', ARGV[3])
                return 1
            end
            return 0
            """, Long.class);

    private final VirtualApiKeyMapper keys;
    private final SysUserMapper users;
    private final StringRedisTemplate redis;
    private final ObjectMapper json;
    private final boolean baseline;

    public KeyAuthenticator(VirtualApiKeyMapper keys, SysUserMapper users, StringRedisTemplate redis,
                            ObjectMapper json, AppProperties settings) {
        this.keys = keys;
        this.users = users;
        this.redis = redis;
        this.json = json;
        baseline = settings.baseline();
    }

    public KeyIdentity authenticate(String header) {
        if (header == null || !header.regionMatches(true, 0, "Bearer ", 0, 7)) {
            throw ApiException.unauthorized();
        }
        String raw = header.substring(7);
        if (!KEY_FORM.matcher(raw).matches()) {
            throw ApiException.unauthorized();
        }
        String hash = hash(raw);
        KeyIdentity identity = baseline ? load(hash) : cached(hash);
        if (identity == null || (identity.expiresAt() != null && !identity.expiresAt().isAfter(Instant.now()))) {
            throw ApiException.unauthorized();
        }
        return identity;
    }

    private KeyIdentity cached(String hash) {
        String cacheKey = cacheKey(hash);
        String lease = "~" + UUID.randomUUID();
        boolean fill;
        try {
            String cached = redis.opsForValue().get(cacheKey);
            if ("-".equals(cached)) {
                return null;
            }
            if (cached != null && !cached.startsWith("~")) {
                return json.readValue(cached, KeyIdentity.class);
            }
            fill = cached == null && Boolean.TRUE.equals(redis.opsForValue()
                    .setIfAbsent(cacheKey, lease, Duration.ofSeconds(5)));
        } catch (DataAccessException | JsonProcessingException failure) {
            return load(hash);
        }
        KeyIdentity identity = load(hash);
        if (fill) {
            try {
                redis.execute(FILL, List.of(cacheKey), lease,
                        identity == null ? "-" : json.writeValueAsString(identity),
                        identity == null ? "10" : "60");
            } catch (DataAccessException | JsonProcessingException ignored) {
                // The database result remains usable if the cache write fails.
            }
        }
        return identity;
    }

    private KeyIdentity load(String hash) {
        var key = keys.selectOne(new QueryWrapper<VirtualApiKey>().eq("key_hash", hash));
        if (key == null || !"ACTIVE".equals(key.status)) {
            return null;
        }
        var user = users.selectById(key.userId);
        if (user == null || !"ACTIVE".equals(user.status)) {
            return null;
        }
        return new KeyIdentity(key.id, user.id, key.allowedModels, key.rpmLimit,
                key.quotaLimitMicros, key.quotaUsedMicros, key.version,
                user.quotaLimitMicros, user.quotaUsedMicros, user.version, key.expiresAt);
    }

    public void invalidateOnChange(List<String> hashes) {
        if (hashes.isEmpty()) {
            return;
        }
        var cacheKeys = hashes.stream().map(KeyAuthenticator::cacheKey).toList();
        String marker = "~change:" + UUID.randomUUID();
        // A reader may still query MySQL during the edit. It must not cache the old row.
        redis.execute(BLOCK_FILL, cacheKeys, marker);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                try {
                    redis.execute(CLEAR_BLOCK, cacheKeys, marker);
                } catch (DataAccessException unavailable) {
                    log.warn("API key cache fill remains suspended until the change marker expires");
                }
            }
        });
    }

    public static String hash(String raw) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(raw.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static String cacheKey(String hash) {
        return "gw:auth:" + hash;
    }
}
