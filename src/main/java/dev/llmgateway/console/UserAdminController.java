package dev.llmgateway.console;

import dev.llmgateway.auth.ConsolePrincipal;
import dev.llmgateway.console.UserService.UserView;
import dev.llmgateway.config.AppProperties;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/admin/users")
public class UserAdminController {
    private final UserService users;

    public UserAdminController(UserService users) {
        this.users = users;
    }

    @GetMapping
    List<UserView> list(@RequestParam(required = false) Long userId, @RequestParam(required = false) String status) {
        return users.list(userId, status);
    }

    @PutMapping("/{id}/quota")
    UserView quota(@PathVariable long id, @Valid @RequestBody Limit input) {
        return users.changeQuota(id, input.quotaLimitMicros());
    }

    @PutMapping("/{id}/status")
    UserView status(@RequestAttribute(ConsolePrincipal.ATTRIBUTE) ConsolePrincipal actor, @PathVariable long id,
                    @Valid @RequestBody Status input) {
        return users.changeStatus(actor.userId(), id, input.status());
    }

    record Limit(@NotNull @Min(0) @Max(AppProperties.MAX_QUOTA) Long quotaLimitMicros) {}
    public record Status(@NotBlank String status) {}
}
