package dev.llmgateway.gateway;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.llmgateway.config.ApiException;

import java.nio.charset.StandardCharsets;

public record ChatRequest(String model, boolean stream, String payload,
                          long estimatedPromptTokens, long estimatedCompletionTokens) {
    public static final int DEFAULT_MAX_OUTPUT_TOKENS = 1024;
    public static final int TOKEN_PRICE_MICROS = 1;

    static ChatRequest from(ObjectNode input) {
        if (!input.path("model").isTextual() || !input.path("messages").isArray()
                || input.path("messages").isEmpty()) {
            throw ApiException.invalid("model and a nonempty messages array are required");
        }
        String model = ModelNames.validate(input.path("model").textValue());
        if (input.has("stream") && !input.get("stream").isBoolean()) {
            throw ApiException.invalid("stream must be a boolean");
        }
        boolean stream = input.path("stream").asBoolean(false);
        if (input.has("max_tokens") && input.has("max_completion_tokens")) {
            throw ApiException.invalid("Use one completion token limit");
        }
        JsonNode limit = input.has("max_completion_tokens") ? input.get("max_completion_tokens") : input.get("max_tokens");
        if (limit == null) {
            limit = input.put("max_tokens", DEFAULT_MAX_OUTPUT_TOKENS).get("max_tokens");
        }
        if (!integerWithin(limit, 1, 32768)) {
            throw ApiException.invalid("Completion token limit must be between 1 and 32768");
        }
        JsonNode n = input.path("n");
        if (!n.isMissingNode() && !integerWithin(n, 1, 16)) {
            throw ApiException.invalid("n must be between 1 and 16");
        }
        if (stream) {
            if (input.has("stream_options") && !input.get("stream_options").isObject()) {
                throw ApiException.invalid("stream_options must be an object");
            }
            input.withObject("/stream_options").put("include_usage", true);
        }
        String payload = input.toString();
        int bytes = payload.getBytes(StandardCharsets.UTF_8).length;
        if (bytes > 1_048_576) {
            throw new ApiException(413, "request_too_large", "Chat request exceeds 1 MiB");
        }
        long estimatedPromptTokens = bytes + 16L;
        long estimatedCompletionTokens = (long) limit.intValue() * n.asInt(1);
        return new ChatRequest(model, stream, payload, estimatedPromptTokens, estimatedCompletionTokens);
    }

    private static boolean integerWithin(JsonNode node, int min, int max) {
        return node.isIntegralNumber() && node.canConvertToInt() && node.intValue() >= min && node.intValue() <= max;
    }
}
