package com.adamchung.stockanalysis.groq;

import com.adamchung.stockanalysis.groq.config.GroqProperties;
import com.openai.errors.OpenAIException;
import com.openai.errors.OpenAIServiceException;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClientResponseException;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/** 使用 Spring AI 對同一個 Groq endpoint 發出請求，不啟用 OpenAI 服務。 */
@Component
@ConditionalOnProperty(name = "groq.client", havingValue = "spring-ai")
final class SpringAiGroqModelClient implements AiModelClient {

    private final GroqProperties properties;
    private OpenAiChatModel chatModel;

    /** 保存 Groq 連線設定，首次呼叫才建立 SDK client。 */
    SpringAiGroqModelClient(GroqProperties properties) {
        this.properties = properties;
    }

    /** 單次呼叫 Groq，沿用瀏覽器搜尋、輸出上限與 HTTP fallback 合約。 */
    @Override
    public GroqClient.GeneratedSuggestion generate(String prompt, String model) {
        var options = OpenAiChatOptions.builder()
                .model(model)
                .maxCompletionTokens(1024)
                .reasoningEffort("low")
                .extraBody(Map.of(
                        "tools", List.of(Map.of("type", "browser_search")),
                        "tool_choice", "required"))
                .build();
        try {
            var response = chatModel().call(new Prompt(
                    List.of(new SystemMessage(GroqClient.SYSTEM_PROMPT), new UserMessage(prompt)), options));
            if (response == null || response.getResults().isEmpty()) {
                throw new GroqClientException("Groq returned no choice");
            }
            String text = response.getResult().getOutput().getText();
            if (!StringUtils.hasText(text)) {
                throw new GroqClientException("Groq returned empty text");
            }
            String actualModel = response.getMetadata().getModel();
            return new GroqClient.GeneratedSuggestion(text, StringUtils.hasText(actualModel) ? actualModel : model);
        } catch (OpenAIServiceException exception) {
            String code = exception.code().orElse("");
            String safeError = "model_not_found".equals(code) ? code : "";
            var translated = new RestClientResponseException("Groq HTTP error", exception.statusCode(),
                    "", HttpHeaders.EMPTY, safeError.getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8);
            translated.initCause(exception);
            throw translated;
        } catch (OpenAIException exception) {
            throw new GroqClientException("Groq request failed", exception);
        }
    }

    /** 延遲建立並重用模型；停用 SDK retries，避免 429 被自動重送。 */
    private synchronized OpenAiChatModel chatModel() {
        if (chatModel == null) {
            chatModel = OpenAiChatModel.builder()
                    .options(OpenAiChatOptions.builder()
                            .baseUrl(properties.baseUrl())
                            .apiKey(properties.apiKey())
                            .maxRetries(0)
                            .timeout(Duration.ofSeconds(30))
                            .build())
                    .build();
        }
        return chatModel;
    }
}
