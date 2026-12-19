package dev.llmgateway.console;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import dev.llmgateway.auth.AuthService;
import dev.llmgateway.auth.ConsolePrincipal;
import dev.llmgateway.billing.ModelPricingService;
import dev.llmgateway.console.UserService.UserView;
import dev.llmgateway.gateway.ChannelRouter;
import dev.llmgateway.gateway.ChatRequest;
import dev.llmgateway.gateway.GatewayController;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/auth")
public class AuthController {
    private final AuthService auth;
    private final UserService users;
    private final ChannelRouter router;
    private final ModelPricingService pricing;

    public AuthController(AuthService auth, UserService users, ChannelRouter router, ModelPricingService pricing) {
        this.auth = auth;
        this.users = users;
        this.router = router;
        this.pricing = pricing;
    }

    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    UserView register(@Valid @RequestBody Credentials request) {
        return UserView.from(auth.register(request.username(), request.password()), null);
    }

    @PostMapping("/login")
    Map<String, String> login(@Valid @RequestBody Credentials request) {
        return Map.of("token", auth.login(request.username(), request.password()));
    }

    @GetMapping("/me")
    SessionView me(@RequestAttribute(ConsolePrincipal.ATTRIBUTE) ConsolePrincipal principal) {
        var user = users.view(auth.active(principal.userId()));
        var rates = pricing.snapshot();
        var models = router.modelDirectory().stream().map(m -> {
            var rate = rates.getOrDefault(m.id(), ModelPricingService.DEFAULT_RATE);
            return new GatewayModelView(m.id(), m.status(), rate.inputMicrosPerMillion(),
                    rate.cachedInputMicrosPerMillion(), rate.outputMicrosPerMillion(), rate.custom());
        }).toList();
        var gateway = new GatewayView(GatewayController.BASE_PATH, ChatRequest.TOKEN_PRICE_MICROS,
                ChatRequest.DEFAULT_MAX_OUTPUT_TOKENS, models);
        return new SessionView(user, gateway);
    }

    record Credentials(@NotBlank String username, @NotBlank String password) {}

    record SessionView(@JsonUnwrapped UserView account, GatewayView gateway) {}

    record GatewayModelView(String id, ChannelRouter.ModelStatus status,
                            long inputMicrosPerMillion, long cachedInputMicrosPerMillion,
                            long outputMicrosPerMillion, boolean customPricing) {}

    record GatewayView(String basePath, int tokenPriceMicros, int defaultMaxOutputTokens,
                       List<GatewayModelView> models) {}
}
