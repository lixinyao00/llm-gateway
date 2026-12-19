package dev.llmgateway.gateway;

import dev.llmgateway.config.AppProperties;
import dev.llmgateway.model.UpstreamChannel;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;

@Component
public class ChannelRouter {
    private final ChannelCatalog channels;
    private final AppProperties settings;
    private final ConcurrentHashMap<Long, CircuitBreaker> breakers = new ConcurrentHashMap<>();

    public ChannelRouter(ChannelCatalog channels, AppProperties settings) {
        this.channels = channels;
        this.settings = settings;
    }

    public List<UpstreamChannel> candidates(String model) {
        return channels.enabled().stream().filter(channel -> ModelNames.parse(channel.models).contains(model)).toList();
    }

    public List<String> models(Set<String> allowed) {
        return channels.enabled().stream()
                .filter(channel -> breaker(channel.id).snapshot().state() != CircuitBreaker.State.OPEN)
                .flatMap(channel -> ModelNames.parse(channel.models).stream())
                .filter(model -> allowed.isEmpty() || allowed.contains(model)).distinct().sorted().toList();
    }

    public List<ModelAvailability> modelDirectory() {
        var byModel = new TreeMap<String, ModelStatus>();
        for (var channel : channels.configured()) {
            ModelStatus status = !"ENABLED".equals(channel.status) ? ModelStatus.DISABLED
                    : canRoute(channel) ? ModelStatus.AVAILABLE : ModelStatus.UNAVAILABLE;
            for (String model : ModelNames.parse(channel.models)) {
                byModel.merge(model, status, (a, b) -> a.compareTo(b) >= 0 ? a : b);
            }
        }
        return byModel.entrySet().stream().map(entry -> new ModelAvailability(entry.getKey(), entry.getValue())).toList();
    }

    boolean canRoute(UpstreamChannel channel) {
        return breaker(channel.id).snapshot().state() != CircuitBreaker.State.OPEN;
    }

    public Attempt next(List<UpstreamChannel> remaining) {
        List<UpstreamChannel> eligible = new ArrayList<>(remaining);
        eligible.removeIf(channel -> !canRoute(channel));
        while (!eligible.isEmpty()) {
            long total = eligible.stream().mapToLong(channel -> channel.weight).sum();
            long draw = ThreadLocalRandom.current().nextLong(total);
            for (var iterator = eligible.iterator(); iterator.hasNext(); ) {
                var channel = iterator.next();
                draw -= channel.weight;
                if (draw < 0) {
                    iterator.remove();
                    remaining.remove(channel);
                    CircuitBreaker breaker = breaker(channel.id);
                    long permit = breaker.acquire();
                    if (permit >= 0) {
                        return new Attempt(channel, breaker, permit);
                    }
                    break;
                }
            }
        }
        return null;
    }

    public CircuitBreaker breaker(long channelId) {
        return breakers.computeIfAbsent(channelId,
                ignored -> new CircuitBreaker(settings.failureThreshold(), settings.breakerCooldown(), System::nanoTime));
    }

    public void reset(long channelId) {
        breakers.remove(channelId);
    }

    public enum ModelStatus { DISABLED, UNAVAILABLE, AVAILABLE }

    public record ModelAvailability(String id, ModelStatus status) {}

    public record Attempt(UpstreamChannel channel, CircuitBreaker breaker, long permit) {
        void success() { breaker.success(permit); }
        void failure() { breaker.failure(permit); }
        void abandon() { breaker.abandon(permit); }
    }
}
