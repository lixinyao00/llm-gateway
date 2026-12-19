package dev.llmgateway.console;

import dev.llmgateway.gateway.ChannelCatalog;
import dev.llmgateway.gateway.ChannelRouter;
import dev.llmgateway.gateway.CircuitBreaker;
import dev.llmgateway.model.UpstreamChannel;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/admin")
public class ChannelAdminController {
    private final ChannelCatalog channels;
    private final ChannelRouter router;

    public ChannelAdminController(ChannelCatalog channels, ChannelRouter router) {
        this.channels = channels;
        this.router = router;
    }

    @GetMapping("/channels")
    List<ChannelView> channels() {
        return channels.all().stream().map(ChannelView::from).toList();
    }

    @PostMapping("/channels")
    @ResponseStatus(HttpStatus.CREATED)
    ChannelView create(@Valid @RequestBody ChannelInput input) {
        return save(null, input);
    }

    @PutMapping("/channels/{id}")
    ChannelView update(@PathVariable long id, @Valid @RequestBody ChannelInput input) {
        return save(id, input);
    }

    @PutMapping("/channels/{id}/status")
    ChannelView status(@PathVariable long id, @Valid @RequestBody UserAdminController.Status input) {
        var channel = channels.changeStatus(id, input.status());
        router.reset(id);
        return ChannelView.from(channel);
    }

    @GetMapping("/health/channels")
    List<ChannelHealth> health() {
        return channels.all().stream().map(channel -> {
            var state = router.breaker(channel.id).snapshot();
            return new ChannelHealth(channel.id, channel.name, state.state(), state.failures(),
                    "ENABLED".equals(channel.status));
        }).toList();
    }

    private ChannelView save(Long id, ChannelInput input) {
        var channel = channels.save(id, input.name(), input.provider(), input.baseUrl(), input.apiKey(),
                input.clearApiKey(), input.models(), input.weight(), input.status());
        router.reset(channel.id);
        return ChannelView.from(channel);
    }

    record ChannelInput(@NotBlank @Size(max = 80) String name, @NotBlank @Size(max = 40) String provider,
                        @NotBlank @Size(max = 500) String baseUrl, @Size(max = 1000) String apiKey,
                        @NotBlank @Size(max = 1024) String models, @NotNull @Min(1) @Max(1000) Integer weight,
                        String status, boolean clearApiKey) {}

    record ChannelView(long id, String name, String provider, String baseUrl, String apiKey,
                       String models, int weight, String status) {
        static ChannelView from(UpstreamChannel channel) {
            return new ChannelView(channel.id, channel.name, channel.provider, channel.baseUrl,
                    channel.apiKey == null ? null : "••••••••", channel.models, channel.weight, channel.status);
        }
    }

    record ChannelHealth(long id, String name, CircuitBreaker.State state, int failures, boolean enabled) {}
}
