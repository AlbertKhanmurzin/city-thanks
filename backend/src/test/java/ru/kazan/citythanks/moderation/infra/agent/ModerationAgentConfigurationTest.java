package ru.kazan.citythanks.moderation.infra.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.boot.convert.ApplicationConversionService;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.client.RestClient;
import ru.kazan.citythanks.moderation.domain.agent.AgentResponseValidator;
import ru.kazan.citythanks.moderation.domain.agent.ModerationAgent;
import ru.kazan.citythanks.moderation.infra.VerdictRegistryConfiguration;

import static org.assertj.core.api.Assertions.assertThat;

class ModerationAgentConfigurationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(ModerationAgentConfiguration.class)
            .withInitializer(context -> context.getBeanFactory()
                    .setConversionService(new ApplicationConversionService()))
            .withBean(RestClient.Builder.class, RestClient::builder)
            .withBean(ObjectMapper.class, ObjectMapper::new)
            .withBean(AgentResponseValidator.class, () -> new AgentResponseValidator(
                    new VerdictRegistryConfiguration().verdictRegistry()));

    @Test
    void mockIsDefaultProvider() {
        contextRunner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(ModerationAgent.class)).isInstanceOf(MockAgent.class);
        });
    }

    @Test
    void selectsOllamaProvider() {
        contextRunner
                .withPropertyValues("moderation.agent.provider=ollama")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(ModerationAgent.class)).isInstanceOf(OllamaAgent.class);
                });
    }

    @Test
    void ollamaUsesQwen14bByDefault() {
        contextRunner
                .withPropertyValues("moderation.agent.provider=ollama")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    OllamaAgent agent = (OllamaAgent) context.getBean(ModerationAgent.class);
                    assertThat(ReflectionTestUtils.getField(agent, "model")).isEqualTo("qwen2.5:14b");
                });
    }

    @Test
    void selectsOpenAiProvider() {
        contextRunner
                .withPropertyValues(
                        "moderation.agent.provider=openai",
                        "moderation.agent.openai.api-key=sk-test-key"
                )
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(ModerationAgent.class)).isInstanceOf(OpenAiAgent.class);
                });
    }

    @Test
    void openAiUsesGpt41MiniByDefault() {
        contextRunner
                .withPropertyValues(
                        "moderation.agent.provider=openai",
                        "moderation.agent.openai.api-key=sk-test-key"
                )
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    OpenAiAgent agent = (OpenAiAgent) context.getBean(ModerationAgent.class);
                    assertThat(ReflectionTestUtils.getField(agent, "model")).isEqualTo("gpt-4.1-mini");
                });
    }

    @Test
    void openAiRequiresApiKey() {
        contextRunner
                .withPropertyValues("moderation.agent.provider=openai")
                .run(context -> assertThat(context).hasFailed());
    }
}
