package dev.llmgateway.console;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.llmgateway.auth.ConsolePrincipal;
import dev.llmgateway.console.KeyService.KeyView;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/keys")
public class KeyController {
    private final KeyService keys;

    public KeyController(KeyService keys) {
        this.keys = keys;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    Map<String, Object> create(@RequestAttribute(ConsolePrincipal.ATTRIBUTE) ConsolePrincipal actor,
                               @RequestBody ObjectNode input) {
        return keys.create(actor, input);
    }

    @GetMapping
    List<KeyView> list(@RequestAttribute(ConsolePrincipal.ATTRIBUTE) ConsolePrincipal actor,
                       @RequestParam(required = false) Long userId) {
        return keys.list(actor, userId);
    }

    @PutMapping("/{id}")
    KeyView update(@RequestAttribute(ConsolePrincipal.ATTRIBUTE) ConsolePrincipal actor, @PathVariable long id,
                   @RequestBody ObjectNode input) {
        return keys.update(actor, id, input);
    }

    @PostMapping("/{id}/revoke")
    KeyView revoke(@RequestAttribute(ConsolePrincipal.ATTRIBUTE) ConsolePrincipal actor, @PathVariable long id) {
        return keys.update(actor, id, JsonNodeFactory.instance.objectNode().put("status", "REVOKED"));
    }
}
