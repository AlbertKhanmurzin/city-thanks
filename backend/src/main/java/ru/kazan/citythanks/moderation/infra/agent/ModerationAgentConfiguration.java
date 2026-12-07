package ru.kazan.citythanks.moderation.infra.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;
import ru.kazan.citythanks.moderation.domain.agent.AgentResponseValidator;
import ru.kazan.citythanks.moderation.domain.agent.ModerationAgent;

import java.net.http.HttpClient;
import java.time.Duration;

@Configuration
public class ModerationAgentConfiguration {

    @Bean
    @ConditionalOnProperty(
            prefix = "moderation.agent",
            name = "provider",
            havingValue = "mock",
            matchIfMissing = true
    )
    public ModerationAgent mockModerationAgent() {
        return new MockAgent();
    }

    @Bean
    @ConditionalOnProperty(prefix = "moderation.agent", name = "provider", havingValue = "ollama")
    public ModerationAgent ollamaModerationAgent(
            RestClient.Builder restClientBuilder,
            ObjectMapper objectMapper,
            AgentResponseValidator agentResponseValidator,
            @Value("${moderation.agent.ollama.base-url:http://localhost:11434}") String baseUrl,
            @Value("${moderation.agent.ollama.model:qwen2.5:14b}") String model,
            @Value("${moderation.agent.ollama.temperature:0}") double temperature,
            @Value("${moderation.agent.ollama.seed:42}") int seed,
            @Value("${moderation.agent.ollama.num-predict:1024}") int numPredict,
            @Value("${moderation.agent.ollama.structured-output:true}") boolean structuredOutput,
            @Value("${moderation.agent.ollama.retries:1}") int retries
    ) {
        Object responseFormat = structuredOutput ? OllamaResponseSchema.jsonSchema() : "json";
        return new OllamaAgent(
                restClientBuilder.build(),
                joinUrl(baseUrl, "/api/chat"),
                model,
                new AgentResponseJsonParser(objectMapper),
                agentResponseValidator,
                new OllamaAgentSettings(responseFormat, temperature, seed, numPredict, retries)
        );
    }

    @Bean
    @ConditionalOnProperty(prefix = "moderation.agent", name = "provider", havingValue = "openai")
    public ModerationAgent openAiModerationAgent(
            RestClient.Builder restClientBuilder,
            ObjectMapper objectMapper,
            @Value("${moderation.agent.openai.base-url:https://api.openai.com/v1}") String baseUrl,
            @Value("${moderation.agent.openai.api-key:}") String apiKey,
            @Value("${moderation.agent.openai.model:gpt-4.1-mini}") String model,
            @Value("${moderation.agent.openai.temperature:0}") double temperature,
            @Value("${moderation.agent.openai.structured-output:true}") boolean structuredOutput,
            @Value("${moderation.agent.openai.connect-timeout:5s}") Duration connectTimeout,
            @Value("${moderation.agent.openai.read-timeout:45s}") Duration readTimeout
    ) {
        if (!StringUtils.hasText(apiKey)) {
            throw new IllegalStateException("moderation.agent.openai.api-key не задан");
        }
        requirePositive(connectTimeout, "moderation.agent.openai.connect-timeout");
        requirePositive(readTimeout, "moderation.agent.openai.read-timeout");
        RestClient restClient = restClientBuilder
                .requestFactory(requestFactory(connectTimeout, readTimeout))
                .build();
        return new OpenAiAgent(
                restClient,
                joinUrl(baseUrl, "/chat/completions"),
                apiKey,
                model,
                temperature,
                structuredOutput,
                new AgentResponseJsonParser(objectMapper)
        );
    }

    private static JdkClientHttpRequestFactory requestFactory(Duration connectTimeout, Duration readTimeout) {
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(connectTimeout)
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(readTimeout);
        return requestFactory;
    }

    private static void requirePositive(Duration timeout, String property) {
        if (timeout == null || timeout.isZero() || timeout.isNegative()) {
            throw new IllegalArgumentException(property + " должен быть положительным");
        }
    }

    private static String joinUrl(String baseUrl, String path) {
        String normalized = baseUrl.endsWith("/")
                ? baseUrl.substring(0, baseUrl.length() - 1)
                : baseUrl;
        return normalized + path;
    }
}
