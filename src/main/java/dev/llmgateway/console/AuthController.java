package dev.llmgateway.console;

import dev.llmgateway.auth.AuthService;
import dev.llmgateway.auth.ConsolePrincipal;
import dev.llmgateway.console.UserService.UserView;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/auth")
public class AuthController {
    private final AuthService auth;
    private final UserService users;

    public AuthController(AuthService auth, UserService users) {
        this.auth = auth;
        this.users = users;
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
    UserView me(@RequestAttribute(ConsolePrincipal.ATTRIBUTE) ConsolePrincipal principal) {
        return users.view(auth.active(principal.userId()));
    }

    record Credentials(@NotBlank String username, @NotBlank String password) {}
}
