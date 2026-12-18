package dev.llmgateway.config;

import okhttp3.ConnectionPool;
import okhttp3.OkHttpClient;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

@Configuration
public class HttpClients {
    @Bean
    OkHttpClient upstreamHttp() {
        return new OkHttpClient.Builder()
                .connectionPool(new ConnectionPool(32, 2, TimeUnit.MINUTES))
                .connectTimeout(Duration.ofSeconds(3)).readTimeout(Duration.ofSeconds(30))
                .writeTimeout(Duration.ofSeconds(10)).callTimeout(Duration.ofSeconds(90))
                .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false).build();
    }

    @Bean
    ThreadPoolTaskExecutor upstreamIo() {
        var executor = new ThreadPoolTaskExecutor();
        executor.setThreadNamePrefix("upstream-io-");
        executor.setCorePoolSize(64);
        executor.setMaxPoolSize(64);
        executor.setQueueCapacity(128);
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(125);
        return executor;
    }

    @Bean
    ThreadPoolTaskScheduler taskScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setThreadNamePrefix("audit-relay-");
        return scheduler;
    }

    @Bean
    ThreadPoolTaskScheduler streamHeartbeats() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(2);
        scheduler.setThreadNamePrefix("sse-heartbeat-");
        scheduler.setRemoveOnCancelPolicy(true);
        return scheduler;
    }
}
