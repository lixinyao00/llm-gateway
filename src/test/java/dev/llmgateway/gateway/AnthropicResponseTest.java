package dev.llmgateway.gateway;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.io.IOException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AnthropicResponseTest {
    private final ObjectMapper json = new ObjectMapper();
    private final AnthropicResponse response = new AnthropicResponse(json, "model", "id");
    private final AnthropicResponse.Usage usage = new AnthropicResponse.Usage(42, 10, 7);

    @Test
    void streamsTextAndInterleavedToolsAsSequentialCompleteBlocks() throws Exception {
        var stream = response.new Stream();
        var start = stream.chunk(json.readTree("""
                {"delta":{"content":"你好"}}
                """), new AnthropicResponse.Usage(0, 0, 0));
        assertThat(start).extracting(frame -> frame.path("type").asText())
                .containsExactly("message_start", "content_block_start", "content_block_delta");
        assertThat(start.get(2).at("/delta/text").asText()).isEqualTo("你好");
        assertThat(stream.chunk(json.readTree("""
                {"delta":{"tool_calls":[
                  {"index":1,"id":"b","function":{"name":"Read","arguments":"{}"}},
                  {"index":0,"id":"a","function":{"name":"Read","arguments":"{\\\"x\\\":"}}
                ]}}
                """), usage)).isEmpty();
        assertThat(stream.chunk(json.readTree("""
                {"delta":{"tool_calls":[{"index":0,"function":{"arguments":"1}"}}]},"finish_reason":"tool_calls"}
                """), usage)).isEmpty();

        var end = stream.end(usage);
        assertThat(end).extracting(frame -> frame.path("type").asText()).containsExactly(
                "content_block_stop", "content_block_start", "content_block_delta", "content_block_stop",
                "content_block_start", "content_block_delta", "content_block_stop", "message_delta", "message_stop");
        assertThat(end.get(1).at("/content_block/id").asText()).isEqualTo("a");
        assertThat(end.get(2).at("/delta/partial_json").asText()).isEqualTo("{\"x\":1}");
        assertThat(end.get(4).at("/content_block/id").asText()).isEqualTo("b");
        assertThat(end.get(7).at("/delta/stop_reason").asText()).isEqualTo("tool_use");
        assertThat(end.get(7).at("/usage/input_tokens").asInt()).isEqualTo(32);
        assertThat(end.get(7).at("/usage/cache_read_input_tokens").asInt()).isEqualTo(10);
        assertThat(end.get(7).at("/usage/output_tokens").asInt()).isEqualTo(7);
    }

    @Test
    void truncatedToolArgumentsKeepTheMaxTokensStopReasonInBothFormats() throws Exception {
        JsonNode completion = json.readTree("""
                {"message":{"content":"text","tool_calls":[{"id":"tool","function":{"name":"Read","arguments":"{"}}]},
                 "finish_reason":"length"}
                """);
        var converted = response.completion(completion, usage);
        assertThat(converted.path("stop_reason").asText()).isEqualTo("max_tokens");
        assertThat(converted.at("/content/0/text").asText()).isEqualTo("text");
        assertThat(converted.path("content")).hasSize(1);

        var stream = response.new Stream();
        stream.chunk(json.readTree("""
                {"delta":{"tool_calls":[{"index":0,"id":"tool","function":{"name":"Read","arguments":"{"}}]},
                 "finish_reason":"length"}
                """), usage);
        var end = stream.end(usage);
        assertThat(end).extracting(frame -> frame.path("type").asText()).containsExactly("message_delta", "message_stop");
        assertThat(end.get(0).at("/delta/stop_reason").asText()).isEqualTo("max_tokens");
    }

    @Test
    void invalidUntruncatedToolArgumentsRejectTheCompletion() throws Exception {
        JsonNode choice = json.readTree("""
                {"message":{"tool_calls":[{"id":"tool","function":{"name":"Read","arguments":"{}!"}}]},
                 "finish_reason":"tool_calls"}
                """);
        assertThatThrownBy(() -> response.completion(choice, usage)).isInstanceOf(IOException.class);
    }

    @Test
    void toolFinishRequiresAtLeastOneToolCall() throws Exception {
        var completion = json.readTree("""
                {"message":{"content":null,"tool_calls":[]},"finish_reason":"tool_calls"}
                """);
        var chunk = json.readTree("""
                {"delta":{},"finish_reason":"tool_calls"}
                """);
        assertThatThrownBy(() -> response.completion(completion, usage)).isInstanceOf(IOException.class);
        var stream = response.new Stream();
        assertThatThrownBy(() -> stream.chunk(chunk, usage)).isInstanceOf(IOException.class);
    }
}
