package com.adamchung.stockanalysis.groq;

import com.adamchung.stockanalysis.groq.config.GroqProperties;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SpringAiGroqModelClientTest {

    /** 驗證實際 HTTP payload、404 fallback、成功模型記憶以及 429 不重送。 */
    @Test
    void preservesGroqWireContractAndFallback() throws IOException {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var requests = new CopyOnWriteArrayList<String>();
        var authorization = new CopyOnWriteArrayList<String>();
        server.createContext("/openai/v1/chat/completions", exchange -> {
            try (exchange) {
                requests.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                authorization.add(exchange.getRequestHeaders().getFirst("Authorization"));
                int status = switch (requests.size()) {
                    case 1 -> 404;
                    case 4 -> 429;
                    default -> 200;
                };
                String body = switch (status) {
                    case 404 -> """
                            {"error":{"message":"Not found","code":"model_not_found"}}
                            """;
                    case 429 -> """
                            {"error":{"message":"Quota reached","code":"rate_limit_exceeded"}}
                            """;
                    default -> """
                            {"id":"test","object":"chat.completion","created":1,"model":"served-model",
                            "choices":[{"index":0,"message":{"role":"assistant","content":"研究摘要"},
                            "finish_reason":"stop","logprobs":null}]}
                            """;
                };
                var bytes = body.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(status, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        try {
            var properties = new GroqProperties("http://127.0.0.1:" + server.getAddress().getPort() + "/openai/v1",
                    "test-key", List.of("primary-model", "fallback-model"));
            var client = new GroqClient(RestClient.create(), properties, new SpringAiGroqModelClient(properties));
            assertThat(client.generate("研究提示"))
                    .isEqualTo(new GroqClient.GeneratedSuggestion("研究摘要", "served-model"));
            assertThat(client.generate("研究提示").modelName()).isEqualTo("served-model");
            assertThatThrownBy(() -> client.generate("研究提示"))
                    .isInstanceOf(GroqClientException.class).hasMessageContaining("HTTP 429");

            var mapper = new ObjectMapper();
            var payloads = requests.stream().map(mapper::readTree).toList();
            assertThat(payloads).extracting(json -> json.path("model").asText())
                    .containsExactly("primary-model", "fallback-model", "fallback-model", "fallback-model");
            assertThat(authorization).containsOnly("Bearer test-key");
            for (var payload : payloads) {
                assertThat(payload.at("/messages/1/content").asText()).isEqualTo("研究提示");
                assertThat(payload.at("/tools/0/type").asText()).isEqualTo("browser_search");
                assertThat(payload.path("tool_choice").asText()).isEqualTo("required");
                assertThat(payload.path("reasoning_effort").asText()).isEqualTo("low");
                assertThat(payload.path("max_completion_tokens").asInt()).isEqualTo(1024);
            }
        } finally {
            server.stop(0);
        }
    }
}
