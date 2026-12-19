package dev.llmgateway.gateway;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.llmgateway.config.ApiException;

import java.util.Set;
import java.util.StringJoiner;

final class AnthropicRequest {
    private static final JsonNodeFactory NODES = JsonNodeFactory.instance;
    private static final Set<String> IMAGE_TYPES = Set.of("image/jpeg", "image/png", "image/gif", "image/webp");

    private AnthropicRequest() {}

    static ChatRequest from(ObjectNode body) {
        return convert(body, false);
    }

    static ChatRequest forCounting(ObjectNode body) {
        return convert(body, true);
    }

    private static ChatRequest convert(ObjectNode body, boolean counting) {
        String model = nonblank(body, "model");
        boolean openAiReasoningModel = model.matches("(?:openai/)?(?:o[134]|gpt-5)(?:[-.:].*)?");
        String tokenLimit = openAiReasoningModel ? "max_completion_tokens" : "max_tokens";
        var openAi = NODES.objectNode().put("model", model);
        if (counting) {
            openAi.put(tokenLimit, 1).put("stream", false);
        } else {
            JsonNode maxTokens = body.path("max_tokens");
            if (!maxTokens.isIntegralNumber() || !maxTokens.canConvertToInt() || maxTokens.intValue() < 1) {
                throw ApiException.invalid("max_tokens is required and must be a positive integer");
            }
            openAi.set(tokenLimit, maxTokens);
            if (body.hasNonNull("stream")) {
                openAi.set("stream", body.get("stream"));
            }
        }
        copySampling(body, openAi, "temperature");
        copySampling(body, openAi, "top_p");
        if (body.hasNonNull("stop_sequences")) {
            ArrayNode stop = array(body.path("stop_sequences"), "stop_sequences");
            for (JsonNode sequence : stop) {
                if (!sequence.isTextual() || sequence.textValue().isEmpty()) {
                    throw ApiException.invalid("stop_sequences must contain nonempty strings");
                }
            }
            if (!stop.isEmpty()) {
                openAi.set("stop", stop);
            }
        }

        var messages = openAi.putArray("messages");
        if (body.hasNonNull("system")) {
            String system = textContent(body.get("system"), "system");
            if (!system.isEmpty()) {
                messages.addObject().put("role", openAiReasoningModel ? "developer" : "system").put("content", system);
            }
        }
        ArrayNode history = array(body.path("messages"), "messages");
        if (history.isEmpty()) {
            throw ApiException.invalid("messages must be a nonempty array");
        }
        for (JsonNode message : history) {
            JsonNode content = message.path("content");
            switch (nonblank(message, "role")) {
                case "user" -> userMessage(content, messages);
                case "assistant" -> assistantMessage(content, messages);
                default -> throw ApiException.invalid("Messages must have a user or assistant role");
            }
        }

        if (body.hasNonNull("tools")) {
            ArrayNode tools = array(body.path("tools"), "tools");
            if (!tools.isEmpty()) {
                convertTools(tools, openAi.putArray("tools"));
            }
        }
        if (body.hasNonNull("tool_choice")) {
            toolChoice(body.get("tool_choice"), openAi);
        }
        if (body.hasNonNull("output_config")) {
            outputFormat(object(body.get("output_config"), "output_config"), openAi);
        }
        if (body.hasNonNull("mcp_servers") && !array(body.path("mcp_servers"), "mcp_servers").isEmpty()) {
            throw ApiException.invalid("Server-hosted MCP servers are not supported");
        }
        return ChatRequest.from(openAi);
    }

    private static void copySampling(ObjectNode body, ObjectNode out, String field) {
        if (body.hasNonNull(field)) {
            JsonNode value = body.get(field);
            if (!value.isNumber() || !Double.isFinite(value.doubleValue())
                    || value.doubleValue() < 0 || value.doubleValue() > 1) {
                throw ApiException.invalid(field + " must be a number between 0 and 1");
            }
            out.set(field, value);
        }
    }

    private static void userMessage(JsonNode content, ArrayNode messages) {
        if (content.isTextual()) {
            messages.addObject().put("role", "user").set("content", content);
            return;
        }
        var parts = NODES.arrayNode();
        var toolImages = NODES.arrayNode();
        var text = new StringJoiner("\n");
        boolean image = false;
        var blocks = array(content, "user content");
        if (blocks.isEmpty()) {
            throw ApiException.invalid("user content must be nonempty");
        }
        for (JsonNode block : blocks) {
            switch (nonblank(block, "type")) {
                case "text" -> {
                    String value = text(block, "text");
                    text.add(value);
                    parts.addObject().put("type", "text").put("text", value);
                }
                case "image" -> {
                    parts.add(imagePart(block.path("source")));
                    image = true;
                }
                case "tool_result" -> {
                    if (!parts.isEmpty()) {
                        throw ApiException.invalid("tool_result blocks must precede other user content");
                    }
                    toolResult(block, messages, toolImages);
                }
                default -> throw ApiException.invalid("Unsupported user content block type");
            }
        }
        if (!toolImages.isEmpty()) {
            messages.addObject().put("role", "user").set("content", toolImages.addAll(parts));
        } else if (!parts.isEmpty()) {
            messages.addObject().put("role", "user").set("content", image ? parts : NODES.textNode(text.toString()));
        }
    }

    private static void toolResult(JsonNode block, ArrayNode messages, ArrayNode images) {
        String id = nonblank(block, "tool_use_id");
        var content = block.path("content");
        var text = new StringJoiner("\n");
        if (content.isTextual()) {
            text.add(content.textValue());
        } else if (!content.isNull() && !content.isMissingNode()) {
            for (JsonNode part : array(content, "tool_result content")) {
                switch (nonblank(part, "type")) {
                    case "text" -> text.add(text(part, "text"));
                    case "image" -> {
                        // OpenAI chat tool replies take text. Place the image in the following user turn.
                        images.addObject().put("type", "text").put("text", "Image from tool result " + id);
                        images.add(imagePart(part.path("source")));
                        text.add("[See image attached in the next message.]");
                    }
                    default -> throw ApiException.invalid("Unsupported tool_result content block type");
                }
            }
        }
        String result = (block.path("is_error").asBoolean() ? "Tool error: " : "") + text;
        messages.addObject().put("role", "tool").put("tool_call_id", id).put("content", result);
    }

    private static ObjectNode imagePart(JsonNode source) {
        if (!"base64".equals(source.path("type").asText())) {
            throw ApiException.invalid("Image content requires an inline base64 source");
        }
        String mediaType = nonblank(source, "media_type");
        String data = nonblank(source, "data");
        if (!IMAGE_TYPES.contains(mediaType) || !data.matches("[a-zA-Z0-9+/]+={0,2}")) {
            throw ApiException.invalid("Invalid base64 image type or data");
        }
        var part = NODES.objectNode().put("type", "image_url");
        part.putObject("image_url").put("url", "data:" + mediaType + ";base64," + data);
        return part;
    }

    private static void assistantMessage(JsonNode content, ArrayNode messages) {
        var message = messages.addObject().put("role", "assistant");
        if (content.isTextual()) {
            message.set("content", content);
            return;
        }
        var text = new StringJoiner("\n");
        var calls = NODES.arrayNode();
        for (JsonNode block : array(content, "assistant content")) {
            switch (nonblank(block, "type")) {
                case "text" -> text.add(text(block, "text"));
                case "thinking", "redacted_thinking" -> { /* Signed Anthropic history has no OpenAI equivalent. */ }
                case "tool_use" -> {
                    var function = calls.addObject().put("id", nonblank(block, "id")).put("type", "function")
                            .putObject("function");
                    function.put("name", nonblank(block, "name"))
                            .put("arguments", object(block.path("input"), "tool_use input").toString());
                }
                default -> throw ApiException.invalid("Unsupported assistant content block type");
            }
        }
        if (text.length() == 0 && !calls.isEmpty()) {
            message.putNull("content");
        } else {
            message.put("content", text.toString());
        }
        if (!calls.isEmpty()) {
            message.set("tool_calls", calls);
        }
    }

    private static void convertTools(ArrayNode tools, ArrayNode out) {
        for (JsonNode tool : tools) {
            if (tool.hasNonNull("type") && !"custom".equals(tool.path("type").asText())) {
                throw ApiException.invalid("Server-hosted tool types are not supported");
            }
            var function = out.addObject().put("type", "function").putObject("function")
                    .put("name", nonblank(tool, "name"));
            function.set("parameters", object(tool.path("input_schema"), "input_schema"));
            if (tool.hasNonNull("description")) {
                function.put("description", text(tool, "description"));
            }
            if (tool.hasNonNull("strict")) {
                if (!tool.get("strict").isBoolean()) {
                    throw ApiException.invalid("tool strict must be a boolean");
                }
                function.set("strict", tool.get("strict"));
            }
        }
    }

    private static void toolChoice(JsonNode choice, ObjectNode out) {
        switch (nonblank(choice, "type")) {
            case "auto", "none" -> out.set("tool_choice", choice.path("type"));
            case "any" -> out.put("tool_choice", "required");
            case "tool" -> out.putObject("tool_choice").put("type", "function").putObject("function")
                    .put("name", nonblank(choice, "name"));
            default -> throw ApiException.invalid("Unsupported tool_choice type");
        }
        if (choice.hasNonNull("disable_parallel_tool_use")) {
            if (!choice.get("disable_parallel_tool_use").isBoolean()) {
                throw ApiException.invalid("disable_parallel_tool_use must be a boolean");
            }
            if (choice.get("disable_parallel_tool_use").booleanValue()) {
                out.put("parallel_tool_calls", false);
            }
        }
    }

    private static void outputFormat(ObjectNode config, ObjectNode out) {
        if (config.hasNonNull("format")) {
            JsonNode format = config.path("format");
            if (!"json_schema".equals(format.path("type").asText())) {
                throw ApiException.invalid("output_config.format must use json_schema");
            }
            var schema = out.putObject("response_format").put("type", "json_schema")
                    .putObject("json_schema").put("name", "response");
            schema.set("schema", object(format.path("schema"), "output_config.format.schema"));
        }
    }

    private static String textContent(JsonNode content, String label) {
        if (content.isTextual()) {
            return content.textValue();
        }
        var joined = new StringJoiner("\n");
        for (JsonNode block : array(content, label)) {
            if (!"text".equals(block.path("type").asText())) {
                throw ApiException.invalid(label + " only supports text blocks");
            }
            joined.add(text(block, "text"));
        }
        return joined.toString();
    }

    private static String text(JsonNode node, String field) {
        if (!node.path(field).isTextual()) {
            throw ApiException.invalid(field + " must be a string");
        }
        return node.get(field).textValue();
    }

    private static String nonblank(JsonNode node, String field) {
        String value = text(node, field);
        if (value.isBlank()) {
            throw ApiException.invalid(field + " must be nonempty");
        }
        return value;
    }

    private static ArrayNode array(JsonNode value, String field) {
        if (value instanceof ArrayNode result) {
            return result;
        }
        throw ApiException.invalid(field + " must be an array");
    }

    private static ObjectNode object(JsonNode value, String field) {
        if (value instanceof ObjectNode result) {
            return result;
        }
        throw ApiException.invalid(field + " must be an object");
    }
}
