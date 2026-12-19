package dev.llmgateway.console;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import dev.llmgateway.auth.AuthService;
import dev.llmgateway.auth.ConsolePrincipal;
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

    public AuthController(AuthService auth, UserService users, ChannelRouter router) {
        this.auth = auth;
        this.users = users;
        this.router = router;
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
        var gateway = new GatewayView(GatewayController.BASE_PATH, ChatRequest.TOKEN_PRICE_MICROS,
                ChatRequest.DEFAULT_MAX_OUTPUT_TOKENS, router.modelDirectory());
        return new SessionView(user, gateway);
    }

    record Credentials(@NotBlank String username, @NotBlank String password) {}

    record SessionView(@JsonUnwrapped UserView account, GatewayView gateway) {}

    record GatewayView(String basePath, int tokenPriceMicros, int defaultMaxOutputTokens,
                       List<ChannelRouter.ModelAvailability> models) {}
}
