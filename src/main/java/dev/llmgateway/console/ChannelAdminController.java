package dev.llmgateway.console;

import dev.llmgateway.billing.ModelPricingService;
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

import java.time.Instant;
import java.util.List;
import java.util.TreeMap;
import java.util.TreeSet;

@RestController
@RequestMapping("/api/admin")
public class ChannelAdminController {
    private final ChannelCatalog channels;
    private final ChannelRouter router;
    private final ModelPricingService pricing;

    public ChannelAdminController(ChannelCatalog channels, ChannelRouter router, ModelPricingService pricing) {
        this.channels = channels;
        this.router = router;
        this.pricing = pricing;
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

    @GetMapping("/pricing")
    List<ModelPricingView> pricing() {
        var catalog = new TreeMap<String, ChannelRouter.ModelStatus>();
        for (var entry : router.modelDirectory()) {
            catalog.put(entry.id(), entry.status());
        }
        var rates = pricing.snapshot();
        var models = new TreeSet<String>(catalog.keySet());
        models.addAll(rates.keySet());
        return models.stream().map(model -> {
            var rate = rates.getOrDefault(model, ModelPricingService.DEFAULT_RATE);
            return new ModelPricingView(model, rate.inputMicrosPerMillion(), rate.cachedInputMicrosPerMillion(),
                    rate.outputMicrosPerMillion(), rate.custom(), catalog.containsKey(model),
                    catalog.get(model), rate.updatedAt());
        }).toList();
    }

    @PutMapping("/pricing")
    ModelPricingView savePricing(@Valid @RequestBody PricingInput input) {
        String normalized = input.model().strip();
        var saved = pricing.save(normalized, input.inputMicrosPerMillion(),
                input.cachedInputMicrosPerMillion(), input.outputMicrosPerMillion());
        var catalog = new TreeMap<String, ChannelRouter.ModelStatus>();
        for (var entry : router.modelDirectory()) {
            catalog.put(entry.id(), entry.status());
        }
        return new ModelPricingView(normalized, saved.inputMicrosPerMillion(), saved.cachedInputMicrosPerMillion(),
                saved.outputMicrosPerMillion(), saved.custom(), catalog.containsKey(normalized),
                catalog.get(normalized), saved.updatedAt());
    }

    @DeleteMapping("/pricing")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void deletePricing(@RequestParam String model) {
        pricing.delete(model);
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

    record PricingInput(@NotBlank @Size(max = 128) String model,
                        @NotNull @Min(0) @Max(ModelPricingService.MAX_PRICE_MICROS_PER_MILLION) Long inputMicrosPerMillion,
                        @NotNull @Min(0) @Max(ModelPricingService.MAX_PRICE_MICROS_PER_MILLION) Long cachedInputMicrosPerMillion,
                        @NotNull @Min(0) @Max(ModelPricingService.MAX_PRICE_MICROS_PER_MILLION) Long outputMicrosPerMillion) {}

    record ModelPricingView(String model, long inputMicrosPerMillion, long cachedInputMicrosPerMillion,
                            long outputMicrosPerMillion, boolean custom, boolean inCatalog,
                            ChannelRouter.ModelStatus status, Instant updatedAt) {}
}
