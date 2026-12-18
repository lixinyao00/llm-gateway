package dev.llmgateway.billing;

import dev.llmgateway.config.ApiException;
import dev.llmgateway.config.RedisScripts;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;
import java.util.UUID;

@Component
public class QuotaAccounts {
    private static final Logger log = LoggerFactory.getLogger(QuotaAccounts.class);
    private static final DefaultRedisScript<Long> CAP = RedisScripts.load("cap");
    private final StringRedisTemplate redis;

    public QuotaAccounts(StringRedisTemplate redis) {
        this.redis = redis;
    }

    public Long usage(String account) {
        try {
            Object value = redis.opsForHash().get(account, "used");
            return value == null ? null : Long.valueOf(value.toString());
        } catch (DataAccessException unavailable) {
            return null;
        }
    }

    public static String user(long id) {
        return "gw:quota:user:" + id;
    }

    public static String key(long id) {
        return "gw:quota:key:" + id;
    }

    // Lower the Redis cap while the MySQL row is locked. Publish increases only after commit.
    public void changeCap(String account, long used, long before, long after, long version) {
        var token = UUID.randomUUID().toString();
        if (before == after) {
            // With the SQL row locked, a same-value update can repair a provisional cap after rollback.
            apply(account, "install", used, after, version + 1, token);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                if (after > before) {
                    try {
                        apply(account, "install", used, after, version + 1, token);
                    } catch (DataAccessException unavailable) {
                        log.warn("Quota raise for {} will synchronize on the next fresh key authorization", account);
                    }
                }
            }

            @Override
            public void afterCompletion(int status) {
                if (status == STATUS_ROLLED_BACK && after < before) {
                    try {
                        apply(account, "rollback", used, before, version, token);
                    } catch (DataAccessException unavailable) {
                        log.warn("Quota change rollback for {} needs a fresh DB revision or a same-value quota update", account);
                    }
                }
            }
        });
        if (after < before) {
            apply(account, "install", used, after, version + 1, token);
        }
    }

    private void apply(String account, String operation, long used, long limit, long version, String token) {
        Long result = redis.execute(CAP, List.of(account), operation, Long.toString(used),
                Long.toString(limit), Long.toString(version), token);
        if (!Long.valueOf(1).equals(result)) {
            throw new ApiException(409, "quota_conflict", "Limit is below used or reserved quota");
        }
    }
}
