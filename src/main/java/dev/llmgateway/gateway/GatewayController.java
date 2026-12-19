package dev.llmgateway.gateway;

import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.llmgateway.auth.KeyAuthenticator;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.context.request.async.DeferredResult;

import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping(GatewayController.BASE_PATH)
public class GatewayController {
    public static final String BASE_PATH = "/v1";
    private final KeyAuthenticator keys;
    private final ChannelRouter router;
    private final ChatProxy proxy;

    public GatewayController(KeyAuthenticator keys, ChannelRouter router, ChatProxy proxy) {
        this.keys = keys;
        this.router = router;
        this.proxy = proxy;
    }

    @GetMapping("/models")
    Map<String, ?> models(@RequestHeader(value = "Authorization", required = false) String authorization) {
        var key = keys.authenticate(authorization);
        var models = router.models(ModelNames.parse(key.allowedModels())).stream()
                .map(model -> Map.of("id", model, "object", "model", "created", 0, "owned_by", "llm-gateway")).toList();
        return Map.of("object", "list", "data", models);
    }

    @PostMapping("/chat/completions")
    DeferredResult<Object> chat(@RequestHeader(value = "Authorization", required = false) String authorization,
                                @RequestBody ObjectNode body, HttpServletResponse response) {
        var key = keys.authenticate(authorization);
        String requestId = UUID.randomUUID().toString();
        response.setHeader("X-Request-Id", requestId);
        return proxy.forward(key, ChatRequest.from(body), requestId);
    }
}
