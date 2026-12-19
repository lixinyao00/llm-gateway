package dev.llmgateway.gateway;

import dev.llmgateway.config.RedisScripts;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
public class SlidingWindowLimiter {
    private static final DefaultRedisScript<Long> SCRIPT = RedisScripts.load("rate");
    private final StringRedisTemplate redis;
    private final LocalSlidingWindow local = new LocalSlidingWindow(4096, 250_000, System::nanoTime);

    public SlidingWindowLimiter(StringRedisTemplate redis) {
        this.redis = redis;
    }

    public boolean allow(long keyId, int rpm, String requestId) {
        try {
            Long result = redis.execute(SCRIPT, List.of(window(keyId)), Integer.toString(rpm), requestId);
            return Long.valueOf(1).equals(result);
        } catch (DataAccessException unavailable) {
            return local.allow(keyId, rpm, requestId);
        }
    }

    public void release(long keyId, String requestId) {
        local.release(keyId, requestId);
        try {
            redis.opsForZSet().remove(window(keyId), requestId);
        } catch (DataAccessException unavailable) {
            // If Redis is unreachable, the admission will age out of its sliding window.
        }
    }

    private static String window(long keyId) {
        return "gw:rpm:" + keyId;
    }
}
