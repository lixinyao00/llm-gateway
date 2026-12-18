package dev.llmgateway.config;

import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.script.DefaultRedisScript;

public final class RedisScripts {
    private RedisScripts() {}

    public static DefaultRedisScript<Long> load(String name) {
        DefaultRedisScript<Long> script = new DefaultRedisScript<>();
        script.setLocation(new ClassPathResource("lua/" + name + ".lua"));
        script.setResultType(Long.class);
        return script;
    }
}
