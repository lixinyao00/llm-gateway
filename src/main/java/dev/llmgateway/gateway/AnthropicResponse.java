package dev.llmgateway.gateway;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;

final class AnthropicResponse {
    private static final int MAX_TOOL_ARGUMENT_CHARS = 8_388_608;
    private static final int MAX_TOOL_IDENTIFIER_CHARS = 512;
    private final ObjectMapper json;
    private final String model;
    private final String messageId;

    AnthropicResponse(ObjectMapper json, String model, String requestId) {
        this.json = json;
        this.model = model;
        messageId = "msg_" + requestId.replace("-", "");
    }

    ObjectNode completion(JsonNode choice, Usage usage) throws IOException {
        var result = message(usage);
        var content = result.withArray("content");
        JsonNode upstream = choice.path("message");
        String text = text(upstream);
        if (!text.isEmpty()) {
            content.add(textBlock(text));
        }
        JsonNode tools = upstream.path("tool_calls");
        String finishReason = choice.path("finish_reason").asText("");
        if (tools.isArray()) {
            for (JsonNode call : tools) {
                var function = call.path("function");
                var block = toolBlock(call.path("id").asText(""), function.path("name").asText(""),
                        function.path("arguments").asText(""), finishReason);
                if (block != null) {
                    content.add(block);
                }
            }
        }
        result.put("stop_reason", stopReason(finishReason, tools.isArray() && !tools.isEmpty()));
        return result;
    }

    private ObjectNode message(Usage usage) {
        var result = event("message").put("id", messageId).put("role", "assistant").put("model", model);
        result.putNull("stop_reason").putNull("stop_sequence");
        result.putArray("content");
        result.set("usage", usage(usage));
        return result;
    }

    private ObjectNode usage(Usage usage) {
        return json.createObjectNode()
                .put("input_tokens", usage.prompt() - usage.cached())
                .put("cache_read_input_tokens", usage.cached())
                .put("cache_creation_input_tokens", 0)
                .put("output_tokens", usage.output());
    }

    private ObjectNode textBlock(String text) {
        return event("text").put("text", text);
    }

    private ObjectNode toolBlock(String id, String name, String arguments, String finishReason) throws IOException {
        boolean truncated = "length".equals(finishReason);
        try {
            if (id.isBlank() || id.length() > MAX_TOOL_IDENTIFIER_CHARS
                    || name.isBlank() || name.length() > MAX_TOOL_IDENTIFIER_CHARS) {
                throw new IOException("Invalid upstream tool ID or name");
            }
            if (truncated && arguments.isBlank()) {
                return null;
            }
            var block = event("tool_use").put("id", id).put("name", name);
            block.set("input", toolInput(arguments));
            return block;
        } catch (IOException invalid) {
            if (truncated) {
                return null;
            }
            throw invalid;
        }
    }

    private JsonNode toolInput(String arguments) throws IOException {
        if (arguments.isBlank()) {
            return json.createObjectNode();
        }
        JsonNode input = json.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(arguments);
        if (!input.isObject()) {
            throw new IOException("Upstream tool arguments are not an object");
        }
        return input;
    }

    private ObjectNode event(String type) {
        return json.createObjectNode().put("type", type);
    }

    private ObjectNode contentEvent(String type, int index, String field, ObjectNode value) {
        var frame = event(type).put("index", index);
        frame.set(field, value);
        return frame;
    }

    private static String text(JsonNode upstream) {
        String content = upstream.path("content").asText("");
        return content.isEmpty() ? upstream.path("refusal").asText("") : content;
    }

    private static String stopReason(String reason, boolean hasTools) throws IOException {
        return switch (reason) {
            case "length" -> "max_tokens";
            case "content_filter" -> "refusal";
            case "tool_calls", "function_call" -> {
                if (!hasTools) {
                    throw new IOException("Upstream finished with a tool call but provided no tool calls");
                }
                yield "tool_use";
            }
            default -> hasTools ? "tool_use" : "end_turn";
        };
    }

    record Usage(long prompt, long cached, long output) {}

    final class Stream {
        private final TreeMap<Integer, PendingTool> tools = new TreeMap<>();
        private boolean started;
        private boolean textStarted;
        private int argumentChars;
        private String finishReason = "";

        List<ObjectNode> chunk(JsonNode choice, Usage usage) throws IOException {
            if (choice.isMissingNode()) {
                return List.of();
            }
            JsonNode delta = choice.path("delta");
            bufferTools(delta.path("tool_calls"));
            if (choice.path("finish_reason").isTextual()) {
                finishReason = choice.get("finish_reason").textValue();
                stopReason(finishReason, !tools.isEmpty());
            }
            var events = new ArrayList<ObjectNode>();
            if (!started) {
                var start = event("message_start");
                start.set("message", message(usage));
                events.add(start);
                started = true;
            }
            String text = text(delta);
            if (!text.isEmpty()) {
                if (!textStarted) {
                    events.add(contentEvent("content_block_start", 0, "content_block", textBlock("")));
                    textStarted = true;
                }
                events.add(contentEvent("content_block_delta", 0, "delta", event("text_delta").put("text", text)));
            }
            return events;
        }

        // OpenAI can interleave tool fragments. Emit each complete tool as one ordered Anthropic block.
        private void bufferTools(JsonNode calls) throws IOException {
            if (!calls.isArray()) {
                return;
            }
            for (JsonNode call : calls) {
                JsonNode index = call.path("index");
                if (!index.isIntegralNumber() || !index.canConvertToInt() || index.intValue() < 0 || index.intValue() >= 128) {
                    throw new IOException("Invalid upstream tool call index");
                }
                var tool = tools.computeIfAbsent(index.intValue(), ignored -> new PendingTool());
                var function = call.path("function");
                if (call.path("id").isTextual()) {
                    tool.id = call.get("id").textValue();
                }
                if (function.path("name").isTextual()) {
                    tool.name = function.get("name").textValue();
                }
                if (tool.id.length() > MAX_TOOL_IDENTIFIER_CHARS || tool.name.length() > MAX_TOOL_IDENTIFIER_CHARS) {
                    throw new IOException("Upstream tool ID or name is too long");
                }
                String arguments = function.path("arguments").asText("");
                argumentChars += arguments.length();
                if (argumentChars > MAX_TOOL_ARGUMENT_CHARS) {
                    throw new IOException("Upstream tool arguments are too large");
                }
                tool.arguments.append(arguments);
            }
        }

        List<ObjectNode> end(Usage usage) throws IOException {
            var events = new ArrayList<ObjectNode>();
            int index = 0;
            if (textStarted) {
                events.add(event("content_block_stop").put("index", index++));
            }
            for (PendingTool tool : tools.values()) {
                var block = toolBlock(tool.id, tool.name, tool.arguments.toString(), finishReason);
                if (block == null) {
                    continue;
                }
                String input = block.get("input").toString();
                block.putObject("input");
                events.add(contentEvent("content_block_start", index, "content_block", block));
                events.add(contentEvent("content_block_delta", index, "delta",
                        event("input_json_delta").put("partial_json", input)));
                events.add(event("content_block_stop").put("index", index++));
            }
            var end = event("message_delta");
            end.putObject("delta").put("stop_reason", stopReason(finishReason, !tools.isEmpty())).putNull("stop_sequence");
            end.set("usage", usage(usage));
            events.add(end);
            events.add(event("message_stop"));
            return events;
        }
    }

    private static final class PendingTool {
        private String id = "";
        private String name = "";
        private final StringBuilder arguments = new StringBuilder();
    }
}
