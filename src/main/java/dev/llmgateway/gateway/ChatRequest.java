package dev.llmgateway.gateway;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.llmgateway.config.ApiException;

import java.nio.charset.StandardCharsets;

public record ChatRequest(String model, boolean stream, String payload,
                          long estimatedPromptTokens, long estimatedCompletionTokens) {
    public static final int DEFAULT_MAX_OUTPUT_TOKENS = 1024;
    public static final int MAX_OUTPUT_TOKENS = 262_144;
    static final int MAX_REQUEST_BYTES = 1_048_576;
    public static final int TOKEN_PRICE_MICROS = 1;

    static ChatRequest from(ObjectNode input) {
        if (!input.path("model").isTextual() || !input.path("messages").isArray()
                || input.path("messages").isEmpty()) {
            throw ApiException.invalid("model and a nonempty messages array are required");
        }
        String model = ModelNames.validate(input.path("model").textValue());
        stripNull(input, "stream");
        if (input.hasNonNull("stream") && !input.get("stream").isBoolean()) {
            throw ApiException.invalid("stream must be a boolean");
        }
        boolean stream = input.path("stream").asBoolean(false);
        stripNull(input, "max_tokens");
        stripNull(input, "max_completion_tokens");
        JsonNode limit;
        if (input.hasNonNull("max_tokens") && input.hasNonNull("max_completion_tokens")) {
            validateOutputLimit(input.get("max_tokens"));
            validateOutputLimit(input.get("max_completion_tokens"));
            input.remove("max_tokens");
            limit = input.get("max_completion_tokens");
        } else if (input.hasNonNull("max_completion_tokens")) {
            limit = input.get("max_completion_tokens");
        } else if (input.hasNonNull("max_tokens")) {
            limit = input.get("max_tokens");
        } else {
            limit = input.put("max_tokens", DEFAULT_MAX_OUTPUT_TOKENS).get("max_tokens");
        }
        validateOutputLimit(limit);
        stripNull(input, "n");
        if (input.hasNonNull("n") && !integerWithin(input.get("n"), 1, 16)) {
            throw ApiException.invalid("n must be between 1 and 16");
        }
        int nValue = input.hasNonNull("n") ? input.get("n").intValue() : 1;
        stripNull(input, "stream_options");
        if (stream) {
            if (input.hasNonNull("stream_options") && !input.get("stream_options").isObject()) {
                throw ApiException.invalid("stream_options must be an object");
            }
            input.withObject("/stream_options").put("include_usage", true);
        } else {
            input.remove("stream_options");
        }
        String payload = input.toString();
        int bytes = payload.getBytes(StandardCharsets.UTF_8).length;
        if (bytes > MAX_REQUEST_BYTES) {
            throw new ApiException(413, "request_too_large", "Chat request exceeds 1 MiB");
        }
        long estimatedPromptTokens = bytes + 16L;
        long estimatedCompletionTokens = (long) limit.intValue() * nValue;
        return new ChatRequest(model, stream, payload, estimatedPromptTokens, estimatedCompletionTokens);
    }

    private static void stripNull(ObjectNode input, String field) {
        if (input.has(field) && input.get(field).isNull()) {
            input.remove(field);
        }
    }

    private static void validateOutputLimit(JsonNode limit) {
        if (!integerWithin(limit, 1, MAX_OUTPUT_TOKENS)) {
            throw ApiException.invalid("Completion token limit must be between 1 and " + MAX_OUTPUT_TOKENS);
        }
    }

    private static boolean integerWithin(JsonNode node, int min, int max) {
        return node.isIntegralNumber() && node.canConvertToInt() && node.intValue() >= min && node.intValue() <= max;
    }
}
