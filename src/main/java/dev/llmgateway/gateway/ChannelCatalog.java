package dev.llmgateway.gateway;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import dev.llmgateway.config.ApiException;
import dev.llmgateway.mapper.UpstreamChannelMapper;
import dev.llmgateway.model.UpstreamChannel;
import okhttp3.HttpUrl;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

@Service
public class ChannelCatalog {
    private final UpstreamChannelMapper channels;
    private final ChannelSecrets secrets;
    private final AtomicLong cacheRevision = new AtomicLong();
    private List<UpstreamChannel> configured = List.of();
    private long loadedRevision = -1;
    private long refreshedAt;

    public ChannelCatalog(UpstreamChannelMapper channels, ChannelSecrets secrets) {
        this.channels = channels;
        this.secrets = secrets;
    }

    public List<UpstreamChannel> all() {
        return channels.selectList(new QueryWrapper<UpstreamChannel>().orderByDesc("id"));
    }

    public List<UpstreamChannel> enabled() {
        return configured().stream().filter(channel -> "ENABLED".equals(channel.status)).toList();
    }

    public synchronized List<UpstreamChannel> configured() {
        long revision = cacheRevision.get();
        long now = System.nanoTime();
        if (loadedRevision != revision || now - refreshedAt >= 2_000_000_000L) {
            configured = List.copyOf(channels.selectList(new QueryWrapper<UpstreamChannel>()));
            loadedRevision = revision;
            refreshedAt = now;
        }
        return configured;
    }

    @Transactional
    public UpstreamChannel save(Long id, String name, String provider, String url, String apiKey,
                                boolean clearApiKey, String models, int weight, String status) {
        var parsed = HttpUrl.parse(url);
        if (parsed == null || !parsed.username().isEmpty() || !parsed.password().isEmpty()
                || parsed.query() != null || parsed.fragment() != null) {
            throw ApiException.invalid("baseUrl must be an HTTP(S) URL without credentials, query or fragment");
        }
        String base = parsed.toString().replaceFirst("/+$", "");
        if (!base.endsWith("/v1")) {
            base += "/v1";
        }
        String normalizedModels = ModelNames.normalize(models);
        if (normalizedModels.isEmpty()) {
            throw ApiException.invalid("At least one model must be configured");
        }

        boolean replaceKey = apiKey != null && !apiKey.isBlank();
        if (clearApiKey && replaceKey) {
            throw ApiException.invalid("Choose either a replacement API key or clearApiKey");
        }

        UpstreamChannel channel = new UpstreamChannel();
        channel.id = id;
        channel.name = name.strip();
        channel.provider = provider.strip();
        channel.baseUrl = base;
        if (replaceKey) {
            if (!apiKey.matches("[!-~]+")) {
                throw ApiException.invalid("Channel API key must contain visible ASCII without spaces");
            }
            channel.apiKey = secrets.encrypt(apiKey);
        }
        channel.models = normalizedModels;
        channel.weight = weight;
        channel.status = status == null ? "ENABLED" : validateStatus(status);
        channel.updatedAt = Instant.now();
        if (id == null) {
            channels.insert(channel);
        } else {
            UpstreamChannel previous = channels.lock(id);
            if (previous == null) {
                throw ApiException.missing("Channel not found");
            }
            if (previous.apiKey != null && !replaceKey && !clearApiKey
                    && !sameOrigin(HttpUrl.parse(previous.baseUrl), parsed)) {
                throw new ApiException(409, "channel_key_required",
                        "Changing the channel origin requires a new API key or explicit clearance");
            }
            channels.update(channel, new UpdateWrapper<UpstreamChannel>().eq("id", id)
                    .set(clearApiKey, "api_key", null));
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                invalidate();
            }
        });
        return channels.selectById(channel.id);
    }

    private static boolean sameOrigin(HttpUrl previous, HttpUrl next) {
        return previous != null && previous.scheme().equals(next.scheme())
                && previous.host().equals(next.host()) && previous.port() == next.port();
    }

    public UpstreamChannel changeStatus(long id, String status) {
        int count = channels.update(null, new UpdateWrapper<UpstreamChannel>().eq("id", id)
                .set("status", validateStatus(status)).set("updated_at", Instant.now()));
        if (count == 0) {
            throw ApiException.missing("Channel not found");
        }
        invalidate();
        return channels.selectById(id);
    }

    private void invalidate() {
        // The commit callback can still hold a JDBC connection while a refresh waits for one.
        cacheRevision.incrementAndGet();
    }

    private static String validateStatus(String status) {
        if (!List.of("ENABLED", "DISABLED").contains(status)) {
            throw ApiException.invalid("Invalid channel status");
        }
        return status;
    }
}
