package dev.llmgateway.gateway;

import dev.llmgateway.config.AppProperties;
import dev.llmgateway.mapper.UpstreamChannelMapper;
import dev.llmgateway.model.UpstreamChannel;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class RoutingAndRateTest {
    @Test
    void openHalfOpenAndSingleProbe() {
        var clock = new AtomicLong();
        var breaker = new CircuitBreaker(3, Duration.ofSeconds(30), clock::get);
        long parallel = breaker.acquire();
        breaker.failure(breaker.acquire());
        breaker.failure(breaker.acquire());
        breaker.failure(breaker.acquire());
        breaker.success(parallel);
        assertThat(breaker.snapshot().state()).isEqualTo(CircuitBreaker.State.OPEN);
        assertThat(breaker.acquire()).isEqualTo(-1);

        clock.addAndGet(Duration.ofSeconds(30).toNanos());
        assertThat(breaker.snapshot().state()).isEqualTo(CircuitBreaker.State.HALF_OPEN);
        long probe = breaker.acquire();
        assertThat(probe).isNotNegative();
        assertThat(breaker.acquire()).isEqualTo(-1);
        breaker.failure(probe);
        assertThat(breaker.snapshot().state()).isEqualTo(CircuitBreaker.State.OPEN);
        clock.addAndGet(Duration.ofSeconds(30).toNanos());
        breaker.success(breaker.acquire());
        assertThat(breaker.snapshot().state()).isEqualTo(CircuitBreaker.State.CLOSED);
        assertThat(breaker.snapshot().failures()).isZero();
    }

    @Test
    void routerRemovesFailedCandidateAndSkipsOpenChannel() {
        var catalog = mock(ChannelCatalog.class);
        var primary = channel(1, 1000);
        var backup = channel(2, 1);
        when(catalog.enabled()).thenReturn(List.of(primary, backup));
        var router = new ChannelRouter(catalog, new AppProperties("", "", "", 0, 1, Duration.ofSeconds(30), false, false));
        var first = router.next(new ArrayList<>(List.of(primary)));
        first.failure();
        var remaining = new ArrayList<>(router.candidates("mock"));
        var retry = router.next(remaining);
        assertThat(retry.channel().id).isEqualTo(backup.id);
        assertThat(router.next(remaining)).isNull();
    }

    @Test
    void invalidationDoesNotWaitForBlockedRefreshAndForcesAnotherRead() throws Exception {
        var mapper = mock(UpstreamChannelMapper.class);
        var current = channel(1, 1);
        var replacement = channel(2, 1);
        var reading = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        when(mapper.selectList(any())).thenAnswer(invocation -> {
            reading.countDown();
            assertThat(release.await(5, TimeUnit.SECONDS)).isTrue();
            return List.of(current);
        }).thenReturn(List.of(replacement));
        when(mapper.update(isNull(), any())).thenReturn(1);
        when(mapper.selectById(1L)).thenReturn(current);

        var catalog = new ChannelCatalog(mapper, mock(ChannelSecrets.class));
        var pool = Executors.newFixedThreadPool(2);
        try {
            var refresh = pool.submit(catalog::enabled);
            assertThat(reading.await(3, TimeUnit.SECONDS)).isTrue();
            pool.submit(() -> catalog.changeStatus(1, "DISABLED")).get(3, TimeUnit.SECONDS);
            release.countDown();
            assertThat(refresh.get(3, TimeUnit.SECONDS)).containsExactly(current);
            assertThat(catalog.enabled()).containsExactly(replacement);
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void invokesLuaAndFallsBackToBoundedLocalWindow() {
        var redis = mock(StringRedisTemplate.class);
        when(redis.execute(any(RedisScript.class), eq(List.of("gw:rpm:7")), eq("1"), eq("redis")))
                .thenReturn(0L);
        when(redis.execute(any(RedisScript.class), eq(List.of("gw:rpm:7")), eq("1"), eq("fallback")))
                .thenThrow(new DataAccessResourceFailureException("offline"));
        var limiter = new SlidingWindowLimiter(redis);
        assertThat(limiter.allow(7, 1, "redis")).isFalse();
        assertThat(limiter.allow(7, 1, "fallback")).isTrue();
        assertThat(limiter.allow(7, 1, "fallback")).isFalse();

        var clock = new AtomicLong();
        var local = new LocalSlidingWindow(1, 2, clock::get);
        assertThat(local.allow(1, 5, "first")).isTrue();
        assertThat(local.allow(2, 5, "other")).isFalse();
        assertThat(local.allow(1, 5, "second")).isTrue();
        assertThat(local.allow(1, 5, "third")).isFalse();
        local.release(1, "first");
        assertThat(local.allow(1, 2, "retry")).isTrue();
        clock.addAndGet(Duration.ofSeconds(60).toNanos());
        assertThat(local.allow(2, 5, "other")).isTrue();
    }

    private static UpstreamChannel channel(long id, int weight) {
        var channel = new UpstreamChannel();
        channel.id = id;
        channel.models = "mock";
        channel.weight = weight;
        channel.status = "ENABLED";
        return channel;
    }
}
