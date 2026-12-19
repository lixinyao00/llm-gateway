package dev.llmgateway.gateway;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.llmgateway.config.ApiException;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AnthropicRequestTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    private static ObjectNode body(String json) throws Exception {
        return (ObjectNode) JSON.readTree(json);
    }

    @Test
    void convertsBasicTextRequest() throws Exception {
        ObjectNode body = body("""
                {
                  "model": "claude-opus-5-5",
                  "max_tokens": 1024,
                  "temperature": 0.5,
                  "top_p": 0.9,
                  "stop_sequences": ["END", "STOP"],
                  "system": [{"type":"text","text":"Be brief","cache_control":{"type":"ephemeral"}}],
                  "metadata": {"user_id": "u1"},
                  "thinking": {"type": "adaptive"},
                  "messages": [
                    {"role": "user", "content": [{"type":"text","text":"Hello"}]},
                    {"role": "assistant", "content": "Hi there"},
                    {"role": "user", "content": "How are you?"}
                  ]
                }
                """);

        ChatRequest request = AnthropicRequest.from(body);
        var payload = (ObjectNode) JSON.readTree(request.payload());

        assertThat(request.model()).isEqualTo("claude-opus-5-5");
        assertThat(request.stream()).isFalse();
        assertThat(payload.get("model").textValue()).isEqualTo("claude-opus-5-5");
        assertThat(payload.get("max_tokens").intValue()).isEqualTo(1024);
        assertThat(payload.get("temperature").doubleValue()).isEqualTo(0.5);
        assertThat(payload.get("top_p").doubleValue()).isEqualTo(0.9);
        assertThat(payload.get("stop")).hasSize(2);
        var messages = payload.get("messages");
        assertThat(messages).hasSize(4);
        assertThat(messages.get(0).get("role").textValue()).isEqualTo("system");
        assertThat(messages.get(0).get("content").textValue()).isEqualTo("Be brief");
        assertThat(messages.get(1).get("content").textValue()).isEqualTo("Hello");
        assertThat(messages.get(2).get("content").textValue()).isEqualTo("Hi there");
        assertThat(messages.get(3).get("content").textValue()).isEqualTo("How are you?");
        assertThat(payload.has("metadata")).isFalse();
        assertThat(payload.has("thinking")).isFalse();
        assertThat(payload.has("cache_control")).isFalse();
    }

    @Test
    void requiresPositiveIntegerMaxTokens() throws Exception {
        assertThatThrownBy(() -> AnthropicRequest.from(body("""
                {"model":"claude-opus-5-5","messages":[{"role":"user","content":"hi"}]}
                """))).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> AnthropicRequest.from(body("""
                {"model":"claude-opus-5-5","max_tokens":0,"messages":[{"role":"user","content":"hi"}]}
                """))).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> AnthropicRequest.from(body("""
                {"model":"claude-opus-5-5","max_tokens":1.5,"messages":[{"role":"user","content":"hi"}]}
                """))).isInstanceOf(ApiException.class);
    }

    @Test
    void openAiReasoningModelsUseTheirCompletionLimitAndDeveloperRole() throws Exception {
        var request = AnthropicRequest.from(body("""
                {"model":"o3-mini","system":"brief","max_tokens":128,"messages":[{"role":"user","content":"hi"}]}
                """));
        var payload = JSON.readTree(request.payload());
        assertThat(payload.path("max_completion_tokens").asInt()).isEqualTo(128);
        assertThat(payload.has("max_tokens")).isFalse();
        assertThat(payload.at("/messages/0/role").asText()).isEqualTo("developer");
        assertThat(request.estimatedCompletionTokens()).isEqualTo(128);
    }

    @Test
    void forCountingForcesMinimalCompletionAndStreamFalse() throws Exception {
        ChatRequest request = AnthropicRequest.forCounting(body("""
                {
                  "model": "claude-opus-5-5",
                  "stream": true,
                  "max_tokens": 4096,
                  "system": "sys",
                  "messages": [{"role":"user","content":"hello"}]
                }
                """));
        var payload = (ObjectNode) JSON.readTree(request.payload());
        assertThat(payload.get("max_tokens").intValue()).isEqualTo(1);
        assertThat(payload.get("stream").booleanValue()).isFalse();
        assertThat(request.stream()).isFalse();
        assertThat(request.estimatedCompletionTokens()).isEqualTo(1);
        assertThat(payload.get("messages")).hasSize(2);
    }

    @Test
    void convertsToolsToolChoiceAndToolRoundTrip() throws Exception {
        ObjectNode body = body("""
                {
                  "model": "claude-opus-5-5",
                  "max_tokens": 1024,
                  "tools": [{
                    "name": "get_weather",
                    "description": "Look up weather",
                    "input_schema": {"type":"object","properties":{"city":{"type":"string"}},"required":["city"]}
                  }],
                  "tool_choice": {"type":"tool","name":"get_weather","disable_parallel_tool_use":true},
                  "messages": [
                    {"role":"user","content":"Weather in Paris?"},
                    {"role":"assistant","content":[
                      {"type":"thinking","thinking":"secret","signature":"sig"},
                      {"type":"text","text":"Checking"},
                      {"type":"tool_use","id":"tu_1","name":"get_weather","input":{"city":"Paris"}}
                    ]},
                    {"role":"user","content":[
                      {"type":"tool_result","tool_use_id":"tu_1","content":[{"type":"text","text":"20C"}]},
                      {"type":"text","text":"And tomorrow?"}
                    ]}
                  ]
                }
                """);
        ChatRequest request = AnthropicRequest.from(body);
        var payload = (ObjectNode) JSON.readTree(request.payload());

        var tool = payload.get("tools").get(0);
        assertThat(tool.get("type").textValue()).isEqualTo("function");
        assertThat(tool.get("function").get("name").textValue()).isEqualTo("get_weather");
        assertThat(tool.get("function").get("description").textValue()).isEqualTo("Look up weather");
        assertThat(tool.get("function").get("parameters").get("type").textValue()).isEqualTo("object");

        var choice = payload.get("tool_choice");
        assertThat(choice.get("type").textValue()).isEqualTo("function");
        assertThat(choice.get("function").get("name").textValue()).isEqualTo("get_weather");
        assertThat(payload.get("parallel_tool_calls").booleanValue()).isFalse();

        var messages = payload.get("messages");
        var assistant = messages.get(1);
        assertThat(assistant.get("content").textValue()).isEqualTo("Checking");
        assertThat(assistant.has("tool_calls")).isTrue();
        var call = assistant.get("tool_calls").get(0);
        assertThat(call.get("id").textValue()).isEqualTo("tu_1");
        assertThat(JSON.readTree(call.get("function").get("arguments").textValue()).get("city").textValue())
                .isEqualTo("Paris");

        var toolMsg = messages.get(2);
        assertThat(toolMsg.get("role").textValue()).isEqualTo("tool");
        assertThat(toolMsg.get("tool_call_id").textValue()).isEqualTo("tu_1");
        assertThat(toolMsg.get("content").textValue()).isEqualTo("20C");

        var userMsg = messages.get(3);
        assertThat(userMsg.get("role").textValue()).isEqualTo("user");
        assertThat(userMsg.get("content").textValue()).isEqualTo("And tomorrow?");
    }

    @Test
    void mapsToolChoiceVariants() throws Exception {
        for (String[] pair : new String[][]{{"auto", "auto"}, {"none", "none"}, {"any", "required"}}) {
            ChatRequest request = AnthropicRequest.from(body("""
                    {"model":"claude-opus-5-5","max_tokens":10,"tool_choice":{"type":"%s"},
                     "messages":[{"role":"user","content":"hi"}]}
                    """.formatted(pair[0])));
            var payload = (ObjectNode) JSON.readTree(request.payload());
            assertThat(payload.get("tool_choice").textValue()).isEqualTo(pair[1]);
        }
    }

    @Test
    void convertsBase64ImageBlock() throws Exception {
        ChatRequest request = AnthropicRequest.from(body("""
                {
                  "model": "claude-opus-5-5",
                  "max_tokens": 100,
                  "messages": [{"role":"user","content":[
                    {"type":"text","text":"Describe"},
                    {"type":"image","source":{"type":"base64","media_type":"image/png","data":"AAAA"}}
                  ]}]
                }
                """));
        var payload = (ObjectNode) JSON.readTree(request.payload());
        var content = payload.get("messages").get(0).get("content");
        assertThat(content.isArray()).isTrue();
        assertThat(content.get(0).get("text").textValue()).isEqualTo("Describe");
        assertThat(content.get(1).get("type").textValue()).isEqualTo("image_url");
        assertThat(content.get(1).get("image_url").get("url").textValue()).isEqualTo("data:image/png;base64,AAAA");
    }

    @Test
    void rejectsUnsupportedContentAndServerHostedTools() throws Exception {
        assertThatThrownBy(() -> AnthropicRequest.from(body("""
                {"model":"claude-opus-5-5","max_tokens":10,"messages":[{"role":"user","content":[
                  {"type":"document","source":{"type":"base64","media_type":"application/pdf","data":"x"}}
                ]}]}
                """))).isInstanceOf(ApiException.class).hasMessageContaining("Unsupported user content");

        assertThatThrownBy(() -> AnthropicRequest.from(body("""
                {"model":"claude-opus-5-5","max_tokens":10,
                 "tools":[{"type":"web_search_20250305","name":"web_search"}],
                 "messages":[{"role":"user","content":"hi"}]}
                """))).isInstanceOf(ApiException.class).hasMessageContaining("Server-hosted");

        assertThatThrownBy(() -> AnthropicRequest.from(body("""
                {"model":"test","max_tokens":10,"messages":[{"role":"user","content":[
                  {"type":"image","source":{"type":"url","url":"https://example.com/img.png"}}
                ]}]}
                """))).isInstanceOf(ApiException.class).hasMessageContaining("inline base64");
    }

    @Test
    void attachesToolResultImagesAfterAllToolReplies() throws Exception {
        ChatRequest request = AnthropicRequest.from(body("""
                {"model":"test","max_tokens":10,"messages":[{"role":"user","content":[
                  {"type":"tool_result","tool_use_id":"a","content":[
                    {"type":"image","source":{"type":"base64","media_type":"image/png","data":"AAAA"}}
                  ]},
                  {"type":"tool_result","tool_use_id":"b","content":"another result"},
                  {"type":"text","text":"Please continue"}
                ]}]}
                """));
        var messages = JSON.readTree(request.payload()).path("messages");
        assertThat(messages.at("/0/tool_call_id").asText()).isEqualTo("a");
        assertThat(messages.at("/1/tool_call_id").asText()).isEqualTo("b");
        assertThat(messages.at("/2/content/1/image_url/url").asText()).isEqualTo("data:image/png;base64,AAAA");
        assertThat(messages.at("/2/content/2/text").asText()).isEqualTo("Please continue");
    }

    @Test
    void mapsOutputConfigFormatToJsonSchemaResponseFormat() throws Exception {
        ChatRequest request = AnthropicRequest.from(body("""
                {
                  "model": "claude-opus-5-5",
                  "max_tokens": 100,
                  "output_config": {"format":{"type":"json_schema","schema":{"type":"object"}}},
                  "messages": [{"role":"user","content":"hi"}]
                }
                """));
        var payload = (ObjectNode) JSON.readTree(request.payload());
        assertThat(payload.get("response_format").get("type").textValue()).isEqualTo("json_schema");
        assertThat(payload.get("response_format").get("json_schema").get("schema").get("type").textValue())
                .isEqualTo("object");
    }
}
