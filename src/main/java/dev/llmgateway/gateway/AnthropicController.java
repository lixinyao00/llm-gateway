package dev.llmgateway.gateway;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.llmgateway.auth.KeyAuthenticator;
import dev.llmgateway.auth.KeyIdentity;
import dev.llmgateway.config.ApiException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.async.DeferredResult;

import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping(AnthropicController.BASE_PATH)
public class AnthropicController {
    public static final String BASE_PATH = "/anthropic/v1";
    public static final String REQUEST_ID = "request-id";
    private final KeyAuthenticator keys;
    private final ChannelRouter router;
    private final ChatProxy proxy;
    private final ObjectMapper json;

    public AnthropicController(KeyAuthenticator keys, ChannelRouter router, ChatProxy proxy, ObjectMapper json) {
        this.keys = keys;
        this.router = router;
        this.proxy = proxy;
        this.json = json;
    }

    @PostMapping("/messages")
    DeferredResult<Object> messages(HttpServletRequest request, HttpServletResponse response) {
        String id = requestId(response);
        var key = authenticate(request);
        return proxy.forwardAnthropic(key, AnthropicRequest.from(readBody(request)), id);
    }

    @PostMapping("/messages/count_tokens")
    Map<String, Long> countTokens(HttpServletRequest request, HttpServletResponse response) {
        String id = requestId(response);
        var key = authenticate(request);
        return Map.of("input_tokens", proxy.countTokens(key, AnthropicRequest.forCounting(readBody(request)), id));
    }

    private ObjectNode readBody(HttpServletRequest request) {
        if (request.getContentLengthLong() > ChatRequest.MAX_REQUEST_BYTES) {
            throw requestTooLarge();
        }
        try {
            byte[] bytes = request.getInputStream().readNBytes(ChatRequest.MAX_REQUEST_BYTES + 1);
            if (bytes.length > ChatRequest.MAX_REQUEST_BYTES) {
                throw requestTooLarge();
            }
            if (json.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(bytes) instanceof ObjectNode body) {
                return body;
            }
        } catch (IOException invalid) {
            throw ApiException.invalid("Invalid JSON request body");
        }
        throw ApiException.invalid("Request body must be a JSON object");
    }

    private static ApiException requestTooLarge() {
        return new ApiException(413, "request_too_large", "Messages request exceeds 1 MiB");
    }

    @GetMapping("/models")
    ModelPage models(@RequestParam(name = "after_id", required = false) String after,
                     @RequestParam(name = "before_id", required = false) String before,
                     @RequestParam(defaultValue = "20") int limit, HttpServletRequest request, HttpServletResponse response) {
        requestId(response);
        var key = authenticate(request);
        if (limit < 1 || limit > 1000 || (after != null && before != null)) {
            throw ApiException.invalid("limit must be between 1 and 1000 and only one cursor may be supplied");
        }
        var models = router.models(ModelNames.parse(key.allowedModels()));
        int start = 0;
        int end = models.size();
        if (after != null) {
            start = cursor(models, after) + 1;
        }
        if (before != null) {
            end = cursor(models, before);
            start = Math.max(0, end - limit);
        }
        var data = models.subList(start, Math.min(end, start + limit)).stream()
                .map(id -> new ModelInfo(id, id, "model", Instant.EPOCH.toString())).toList();
        return new ModelPage(data, before == null ? end - start > limit : start > 0,
                data.isEmpty() ? null : data.get(0).id(), data.isEmpty() ? null : data.get(data.size() - 1).id());
    }

    private static int cursor(List<String> models, String id) {
        int index = models.indexOf(id);
        if (index < 0) {
            throw ApiException.invalid("Unknown model cursor");
        }
        return index;
    }

    private KeyIdentity authenticate(HttpServletRequest request) {
        String authorization = request.getHeader("Authorization");
        String apiKey = request.getHeader("x-api-key");
        return keys.authenticate(authorization != null || apiKey == null ? authorization : "Bearer " + apiKey);
    }

    public static String requestId(HttpServletResponse response) {
        String id = response.getHeader(REQUEST_ID);
        if (id == null) {
            id = UUID.randomUUID().toString();
            response.setHeader(REQUEST_ID, id);
        }
        return id;
    }

    record ModelInfo(String id, String display_name, String type, String created_at) {}

    record ModelPage(List<ModelInfo> data, boolean has_more, String first_id, String last_id) {}
}
