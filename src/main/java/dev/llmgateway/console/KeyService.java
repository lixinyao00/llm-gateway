package dev.llmgateway.console;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.llmgateway.auth.ConsolePrincipal;
import dev.llmgateway.auth.KeyAuthenticator;
import dev.llmgateway.billing.QuotaAccounts;
import dev.llmgateway.config.ApiException;
import dev.llmgateway.gateway.ModelNames;
import dev.llmgateway.mapper.SysUserMapper;
import dev.llmgateway.mapper.VirtualApiKeyMapper;
import dev.llmgateway.model.SysUser;
import dev.llmgateway.model.VirtualApiKey;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.security.SecureRandom;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Base64;
import java.util.List;
import java.util.Map;

@Service
public class KeyService {
    private final VirtualApiKeyMapper keys;
    private final SysUserMapper users;
    private final KeyAuthenticator authenticator;
    private final QuotaAccounts quota;
    private final SecureRandom random = new SecureRandom();

    public KeyService(VirtualApiKeyMapper keys, SysUserMapper users, KeyAuthenticator authenticator,
                      QuotaAccounts quota) {
        this.keys = keys;
        this.users = users;
        this.authenticator = authenticator;
        this.quota = quota;
    }

    @Transactional
    public Map<String, Object> create(ConsolePrincipal actor, ObjectNode input) {
        SysUser user = users.lock(actor.userId());
        if (user == null || !"ACTIVE".equals(user.status)) {
            throw ApiException.unauthorized();
        }
        byte[] entropy = new byte[32];
        random.nextBytes(entropy);
        String raw = "sk-gw-" + Base64.getUrlEncoder().withoutPadding().encodeToString(entropy);
        var key = new VirtualApiKey();
        key.userId = user.id;
        key.keyPrefix = raw.substring(0, 14);
        key.keyHash = KeyAuthenticator.hash(raw);
        key.quotaUsedMicros = 0L;
        key.version = 0L;
        key.status = "ACTIVE";
        key.allowedModels = "";
        key.rpmLimit = 60;
        key.quotaLimitMicros = user.quotaLimitMicros;
        apply(key, input, user.quotaLimitMicros);
        keys.insert(key);
        return Map.of("id", key.id, "apiKey", raw, "keyPrefix", key.keyPrefix);
    }

    public List<KeyView> list(ConsolePrincipal actor, Long requestedUser) {
        Long owner = actor.scope(requestedUser);
        return keys.selectList(new QueryWrapper<VirtualApiKey>()
                        .eq(owner != null, "user_id", owner).orderByDesc("id"))
                .stream().map(key -> KeyView.from(key, quota.usage(QuotaAccounts.key(key.id)))).toList();
    }

    @Transactional
    public KeyView update(ConsolePrincipal actor, long id, ObjectNode input) {
        VirtualApiKey existing = keys.selectById(id);
        if (existing == null) {
            throw ApiException.missing("API key not found");
        }
        actor.scope(existing.userId);
        SysUser owner = users.lock(existing.userId);
        VirtualApiKey key = keys.lock(id);
        long before = key.quotaLimitMicros;
        apply(key, input, owner.quotaLimitMicros);
        if (input.has("status")) {
            String status = text(input.get("status"), "status");
            if (!List.of("ACTIVE", "REVOKED").contains(status)) {
                throw ApiException.invalid("Invalid API key status");
            }
            if ("REVOKED".equals(key.status) && "ACTIVE".equals(status)) {
                throw new ApiException(409, "key_revoked", "Revocation is permanent");
            }
            key.status = status;
        }
        invalidateOnCommit(authenticator, List.of(key.keyHash));
        quota.changeCap(QuotaAccounts.key(key.id), key.quotaUsedMicros, before, key.quotaLimitMicros, key.version);
        if (keys.change(key) != 1) {
            throw new ApiException(409, "quota_conflict", "Limit is below recorded quota usage");
        }
        return KeyView.from(key, quota.usage(QuotaAccounts.key(id)));
    }

    static void invalidateOnCommit(KeyAuthenticator authenticator, List<String> hashes) {
        authenticator.invalidate(hashes);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                authenticator.invalidate(hashes);
            }
        });
    }

    private static void apply(VirtualApiKey key, ObjectNode input, long userLimit) {
        if (input.has("keyName")) {
            key.keyName = text(input.get("keyName"), "keyName").strip();
        }
        if (key.keyName == null || key.keyName.isBlank() || key.keyName.length() > 80) {
            throw ApiException.invalid("Key name must be 1–80 characters");
        }
        if (input.has("allowedModels")) {
            key.allowedModels = ModelNames.normalize(text(input.get("allowedModels"), "allowedModels"));
        }
        if (input.has("rpmLimit")) {
            key.rpmLimit = (int) integer(input.get("rpmLimit"), "rpmLimit", 1, 100_000);
        }
        if (input.has("quotaLimitMicros")) {
            JsonNode limit = input.get("quotaLimitMicros");
            key.quotaLimitMicros = limit.isNull() ? userLimit : integer(limit, "quotaLimitMicros", 0, userLimit);
        }
        if (input.has("expiresAt")) {
            var expires = input.get("expiresAt");
            try {
                key.expiresAt = expires.isNull() ? null : Instant.parse(text(expires, "expiresAt"));
            } catch (DateTimeParseException error) {
                throw ApiException.invalid("expiresAt must be an ISO-8601 instant");
            }
        }
    }

    private static long integer(JsonNode node, String field, long min, long max) {
        if (!node.isIntegralNumber() || !node.canConvertToLong() || node.longValue() < min || node.longValue() > max) {
            throw ApiException.invalid(field + " must be an integer in [" + min + ", " + max + "]");
        }
        return node.longValue();
    }

    private static String text(JsonNode node, String field) {
        if (!node.isTextual()) {
            throw ApiException.invalid(field + " must be a string");
        }
        return node.textValue();
    }

    record KeyView(long id, long userId, String keyName, String keyPrefix, String allowedModels,
                          int rpmLimit, long quotaLimitMicros, long quotaUsedMicros, String status, Instant expiresAt) {
        static KeyView from(VirtualApiKey key, Long liveUsed) {
            return new KeyView(key.id, key.userId, key.keyName, key.keyPrefix, key.allowedModels, key.rpmLimit,
                    key.quotaLimitMicros, liveUsed == null ? key.quotaUsedMicros : liveUsed, key.status, key.expiresAt);
        }
    }
}
