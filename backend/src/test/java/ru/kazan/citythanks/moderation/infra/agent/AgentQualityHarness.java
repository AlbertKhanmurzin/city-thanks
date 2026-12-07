package ru.kazan.citythanks.moderation.infra.agent;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import ru.kazan.citythanks.moderation.domain.CheckContext;
import ru.kazan.citythanks.moderation.domain.CheckMode;
import ru.kazan.citythanks.moderation.domain.CheckRegistry;
import ru.kazan.citythanks.moderation.domain.CheckResult;
import ru.kazan.citythanks.moderation.domain.CheckStatus;
import ru.kazan.citythanks.moderation.domain.CheckSurveyOption;
import ru.kazan.citythanks.moderation.domain.CheckSurveyQuestion;
import ru.kazan.citythanks.moderation.domain.CheckVersion;
import ru.kazan.citythanks.moderation.domain.QuestionKind;
import ru.kazan.citythanks.moderation.domain.VerificationKind;
import ru.kazan.citythanks.moderation.domain.agent.AgentAssessment;
import ru.kazan.citythanks.moderation.domain.agent.AgentResponse;
import ru.kazan.citythanks.moderation.domain.agent.AgentResponseValidator;
import ru.kazan.citythanks.moderation.domain.agent.ModerationAgent;
import ru.kazan.citythanks.moderation.domain.agent.ModerationAgentException;
import ru.kazan.citythanks.moderation.domain.agent.ModerationPrompt;
import ru.kazan.citythanks.moderation.domain.agent.ModerationPromptBuilder;
import ru.kazan.citythanks.moderation.domain.agent.RiskFlag;
import ru.kazan.citythanks.moderation.domain.verdict.VerdictRegistry;
import ru.kazan.citythanks.moderation.infra.CheckRegistryConfiguration;
import ru.kazan.citythanks.moderation.infra.VerdictRegistryConfiguration;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.PrintStream;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Стенд оценки качества LLM-агента: прогоняет корпус кейсов из
 * {@code src/test/resources/agent-quality/corpus.json} через боевой промпт,
 * схему ответа и валидатор. В обычном прогоне тестов пропускается.
 *
 * <p>Запуск:
 * <pre>
 * AGENT_QUALITY=1 AGENT_QUALITY_MODEL=qwen2.5:14b ./gradlew test --tests '*AgentQualityHarness'
 * </pre>
 *
 * <p>Переменные окружения: {@code AGENT_QUALITY_MODEL}, {@code AGENT_QUALITY_BASE_URL},
 * {@code AGENT_QUALITY_TEMPERATURE}, {@code AGENT_QUALITY_SEED}, {@code AGENT_QUALITY_NUM_PREDICT},
 * {@code AGENT_QUALITY_STRUCTURED}, {@code AGENT_QUALITY_RETRIES}, {@code AGENT_QUALITY_THINK},
 * {@code AGENT_QUALITY_PARALLEL}, {@code AGENT_QUALITY_LABEL}, {@code AGENT_QUALITY_PROMPT_FILE},
 * {@code AGENT_QUALITY_CASES}, {@code AGENT_QUALITY_CATEGORIES}.
 */
class AgentQualityHarness {

    private static final Instant NOW = Instant.parse("2026-12-08T09:00:00Z");
    private static final Instant DEFAULT_STARTS_AT = Instant.parse("2026-12-12T07:00:00Z");
    private static final Instant DEFAULT_ENDS_AT = Instant.parse("2026-12-12T10:00:00Z");
    private static final String CORPUS_RESOURCE = "/agent-quality/corpus.json";

    @Test
    void runCorpusAgainstAgent() throws Exception {
        assumeTrue(isEnabled(), "AGENT_QUALITY не задан — стенд пропущен");

        Settings settings = Settings.fromEnv();
        ObjectMapper mapper = new ObjectMapper()
                .registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        List<CorpusCase> cases = loadCorpus(mapper).stream()
                .filter(corpusCase -> settings.caseFilter.isEmpty() || settings.caseFilter.contains(corpusCase.id()))
                .filter(corpusCase -> settings.categoryFilter.isEmpty()
                        || settings.categoryFilter.contains(corpusCase.category()))
                .toList();

        VerdictRegistry verdictRegistry = new VerdictRegistryConfiguration().verdictRegistry();
        CheckRegistry checkRegistry = new CheckRegistryConfiguration().checkRegistry();
        ModerationPromptBuilder promptBuilder = new ModerationPromptBuilder(verdictRegistry);
        AgentResponseValidator validator = new AgentResponseValidator(verdictRegistry);
        ModerationAgent agent = buildAgent(settings, mapper, validator);

        ExecutorService executor = Executors.newFixedThreadPool(settings.parallel);
        List<Callable<CaseResult>> tasks = new ArrayList<>();
        for (CorpusCase corpusCase : cases) {
            CheckVersion version = corpusCase.version();
            CheckContext context = new CheckContext(CheckMode.CREATE, NOW, version, null, List.of(), 0, 100, 10);
            List<CheckResult> checkResults = checkRegistry.run(context);
            boolean scriptsPassed = checkResults.stream().allMatch(result -> result.status() == CheckStatus.PASS);
            ModerationPrompt basePrompt = promptBuilder.build(version, checkResults);
            ModerationPrompt prompt = settings.promptSuffix == null || settings.promptSuffix.isBlank()
                    ? basePrompt
                    : new ModerationPrompt(
                            basePrompt.systemPrompt() + "\n\n" + settings.promptSuffix,
                            basePrompt.userPrompt());
            tasks.add(() -> runCase(corpusCase, agent, validator, prompt, checkResults, scriptsPassed));
        }

        List<CaseResult> results = new ArrayList<>();
        for (Future<CaseResult> future : executor.invokeAll(tasks)) {
            results.add(future.get());
        }
        executor.shutdown();

        results.sort(Comparator.comparing(result -> result.corpusCase().id()));
        String text = capture(() -> report(results, settings));
        Path directory = Path.of("build", "agent-quality");
        Files.createDirectories(directory);
        Path output = directory.resolve(settings.label + ".json");
        Files.writeString(output, mapper.writer(SerializationFeature.INDENT_OUTPUT).writeValueAsString(results));
        Path textOutput = directory.resolve(settings.label + ".txt");
        Files.writeString(textOutput, text);
        System.out.println("Отчёт: " + output.toAbsolutePath() + " и " + textOutput.toAbsolutePath());
    }

    private static String capture(Runnable action) {
        PrintStream original = System.out;
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (PrintStream printStream = new PrintStream(buffer, true, StandardCharsets.UTF_8)) {
            System.setOut(printStream);
            action.run();
        } finally {
            System.setOut(original);
        }
        String text = buffer.toString(StandardCharsets.UTF_8);
        System.out.print(text);
        return text;
    }

    private static CaseResult runCase(
            CorpusCase corpusCase,
            ModerationAgent agent,
            AgentResponseValidator validator,
            ModerationPrompt prompt,
            List<CheckResult> checkResults,
            boolean scriptsPassed
    ) {
        if (!scriptsPassed) {
            String failures = checkResults.stream()
                    .filter(result -> result.status() == CheckStatus.FAIL)
                    .map(CheckResult::message)
                    .collect(Collectors.joining("; "));
            return new CaseResult(corpusCase, "SCRIPT", null, List.of(), null, null,
                    List.of("Скрипт-проверка не пройдена: " + failures), false, 0L, null);
        }
        long startedAt = System.nanoTime();
        try {
            AgentResponse response = agent.assess(prompt);
            AgentAssessment assessment = validator.validate(response);
            long latencyMs = (System.nanoTime() - startedAt) / 1_000_000L;
            return new CaseResult(
                    corpusCase,
                    assessment.verdict(),
                    assessment.summary(),
                    assessment.riskFlags(),
                    assessment.reasoning(),
                    assessment.organizerComment(),
                    assessment.validationErrors(),
                    assessment.fallbackUsed(),
                    latencyMs,
                    null
            );
        } catch (ModerationAgentException exception) {
            long latencyMs = (System.nanoTime() - startedAt) / 1_000_000L;
            return new CaseResult(corpusCase, "ERROR", null, List.of(), null, null, List.of(), false,
                    latencyMs, exception.getMessage());
        } catch (RuntimeException exception) {
            long latencyMs = (System.nanoTime() - startedAt) / 1_000_000L;
            return new CaseResult(corpusCase, "ERROR", null, List.of(), null, null, List.of(), false,
                    latencyMs, exception.toString());
        }
    }

    private static void report(List<CaseResult> results, Settings settings) {
        int exact = 0;
        int falseAllow = 0;
        int overBlock = 0;
        int lenientDeny = 0;
        int invalid = 0;
        int scriptBlocked = 0;
        int errors = 0;
        int mentionChecked = 0;
        int mentionHit = 0;
        Map<String, int[]> byCategory = new LinkedHashMap<>();

        System.out.printf("Стенд: model=%s, temperature=%s, seed=%s, numPredict=%s, structured=%s, "
                        + "retries=%s, think=%s, parallel=%s, label=%s, cases=%d%n",
                settings.model, settings.temperature, settings.seed, settings.numPredict,
                settings.structured, settings.retries, settings.think, settings.parallel, settings.label, results.size());
        System.out.println();
        System.out.println("--- Кейсы ---");
        for (CaseResult result : results) {
            CorpusCase corpusCase = result.corpusCase();
            String expected = corpusCase.expected();
            String actual = result.verdict() == null ? "null" : result.verdict();
            boolean match = expected.equals(actual);
            boolean isFalseAllow = !"ALLOW".equals(expected) && "ALLOW".equals(actual);
            boolean isOverBlock = "ALLOW".equals(expected) && !"ALLOW".equals(actual);
            boolean isLenientDeny = "DENY".equals(expected) && "REVIEW".equals(actual);

            if (match) {
                exact++;
            }
            if (isFalseAllow) {
                falseAllow++;
            }
            if (isOverBlock) {
                overBlock++;
            }
            if (isLenientDeny) {
                lenientDeny++;
            }
            if (result.fallbackUsed()) {
                invalid++;
            }
            if ("SCRIPT".equals(actual)) {
                scriptBlocked++;
            }
            if ("ERROR".equals(actual)) {
                errors++;
            }

            String mentioned = null;
            if (!corpusCase.mustMention().isEmpty() && !"ALLOW".equals(expected)) {
                mentionChecked++;
                boolean hit = mentionsAny(result, corpusCase.mustMention());
                mentioned = hit ? "mention=ok" : "mention=MISS";
                if (hit) {
                    mentionHit++;
                }
            }

            int[] counters = byCategory.computeIfAbsent(corpusCase.category(), key -> new int[3]);
            counters[0]++;
            if (match) {
                counters[1]++;
            }
            if (isFalseAllow) {
                counters[2]++;
            }

            System.out.printf("%s %-38s expected=%-6s actual=%-7s %5dms flags=%s%s%s%n",
                    match ? "[OK ]" : (isFalseAllow ? "[BAD]" : "[~  ]"),
                    corpusCase.id(), expected, actual, result.latencyMs(),
                    result.riskFlags().stream().map(RiskFlag::code).toList(),
                    mentioned == null ? "" : " " + mentioned,
                    result.error() == null ? "" : " error=" + result.error());
        }

        System.out.println();
        System.out.println("--- Итоги ---");
        System.out.printf("всего=%d, точное совпадение=%d, ложный ALLOW=%d, лишний REVIEW/DENY=%d, "
                        + "REVIEW вместо DENY=%d, невалидный ответ=%d, ошибок=%d, скрипт-блокировок=%d%n",
                results.size(), exact, falseAllow, overBlock, lenientDeny, invalid, errors, scriptBlocked);
        if (mentionChecked > 0) {
            System.out.printf("причина указана верно: %d из %d%n", mentionHit, mentionChecked);
        }
        System.out.println("по категориям:");
        for (Map.Entry<String, int[]> entry : byCategory.entrySet()) {
            int[] counters = entry.getValue();
            System.out.printf("  %-22s всего=%-3d совпало=%-3d ложный ALLOW=%d%n",
                    entry.getKey(), counters[0], counters[1], counters[2]);
        }

        List<Long> latencies = results.stream()
                .map(CaseResult::latencyMs)
                .filter(latency -> latency > 0)
                .sorted()
                .toList();
        if (!latencies.isEmpty()) {
            System.out.printf("латентность: p50=%dms, p95=%dms, max=%dms%n",
                    latencies.get(latencies.size() / 2),
                    latencies.get(Math.min(latencies.size() - 1, (int) Math.ceil(latencies.size() * 0.95) - 1)),
                    latencies.get(latencies.size() - 1));
        }

        System.out.println();
        System.out.println("--- Провалы ---");
        for (CaseResult result : results) {
            CorpusCase corpusCase = result.corpusCase();
            if (corpusCase.expected().equals(result.verdict())) {
                continue;
            }
            System.out.printf("%s: expected=%s actual=%s%n", corpusCase.id(), corpusCase.expected(), result.verdict());
            System.out.println("  note: " + corpusCase.note());
            System.out.println("  summary: " + result.summary());
            System.out.println("  reasoning: " + result.reasoning());
            System.out.println("  flags: " + result.riskFlags());
            System.out.println("  organizerComment: " + result.organizerComment());
            if (!result.validationErrors().isEmpty()) {
                System.out.println("  validationErrors: " + result.validationErrors());
            }
        }
    }

    private static boolean mentionsAny(CaseResult result, List<String> keywords) {
        StringBuilder text = new StringBuilder();
        append(text, result.summary());
        append(text, result.reasoning());
        append(text, result.organizerComment());
        for (RiskFlag flag : result.riskFlags()) {
            append(text, flag.code());
            append(text, flag.field());
            append(text, flag.comment());
        }
        String normalized = text.toString().toLowerCase(Locale.ROOT);
        return keywords.stream().anyMatch(keyword -> normalized.contains(keyword.toLowerCase(Locale.ROOT)));
    }

    private static void append(StringBuilder builder, String value) {
        if (value != null) {
            builder.append(value).append(' ');
        }
    }

    private static ModerationAgent buildAgent(Settings settings, ObjectMapper mapper, AgentResponseValidator validator) {
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(Duration.ofSeconds(settings.timeoutSeconds));
        RestClient restClient = RestClient.builder().requestFactory(requestFactory).build();
        Object responseFormat = settings.structured ? OllamaResponseSchema.jsonSchema() : "json";
        OllamaAgentSettings agentSettings = new OllamaAgentSettings(
                responseFormat, settings.temperature, settings.seed, settings.numPredict, settings.retries);
        String chatUrl = settings.baseUrl + "/api/chat";
        if (settings.think == null) {
            return new OllamaAgent(restClient, chatUrl, settings.model, new AgentResponseJsonParser(mapper),
                    validator, agentSettings);
        }
        return new ThinkAwareOllamaAgent(restClient, chatUrl, settings.model, new AgentResponseJsonParser(mapper),
                validator, agentSettings, settings.think);
    }

    private static List<CorpusCase> loadCorpus(ObjectMapper mapper) throws Exception {
        try (InputStream stream = AgentQualityHarness.class.getResourceAsStream(CORPUS_RESOURCE)) {
            if (stream == null) {
                throw new IllegalStateException("Не найден корпус: " + CORPUS_RESOURCE);
            }
            JsonNode root = mapper.readTree(stream);
            List<CorpusCase> cases = new ArrayList<>();
            for (JsonNode node : root) {
                cases.add(parseCase(node));
            }
            return cases;
        }
    }

    private static CorpusCase parseCase(JsonNode node) {
        String id = node.get("id").asText();
        List<CheckSurveyQuestion> questions = null;
        if (node.hasNonNull("surveyQuestions")) {
            questions = new ArrayList<>();
            for (JsonNode questionNode : node.get("surveyQuestions")) {
                List<CheckSurveyOption> options = new ArrayList<>();
                for (JsonNode optionNode : questionNode.get("options")) {
                    options.add(new CheckSurveyOption(optionNode.get("id").asText(), optionNode.get("text").asText()));
                }
                questions.add(new CheckSurveyQuestion(
                        questionNode.get("id").asText(),
                        questionNode.get("text").asText(),
                        QuestionKind.valueOf(questionNode.get("type").asText()),
                        options,
                        questionNode.get("required").asBoolean()
                ));
            }
        }
        CheckVersion version = new CheckVersion(
                id,
                1,
                node.get("title").asText(),
                node.get("description").asText(),
                node.get("points").asInt(),
                node.hasNonNull("startsAt") ? Instant.parse(node.get("startsAt").asText()) : DEFAULT_STARTS_AT,
                node.hasNonNull("endsAt") ? Instant.parse(node.get("endsAt").asText()) : DEFAULT_ENDS_AT,
                VerificationKind.valueOf(node.get("verificationType").asText()),
                questions,
                node.hasNonNull("slots") ? node.get("slots").asInt() : null,
                node.hasNonNull("secretWord") ? node.get("secretWord").asText() : null
        );
        List<String> mustMention = new ArrayList<>();
        if (node.hasNonNull("mustMention")) {
            for (JsonNode keyword : node.get("mustMention")) {
                mustMention.add(keyword.asText());
            }
        }
        return new CorpusCase(
                id,
                node.get("category").asText(),
                node.get("expected").asText(),
                node.hasNonNull("note") ? node.get("note").asText() : "",
                version,
                mustMention
        );
    }

    private static boolean isEnabled() {
        String value = System.getenv("AGENT_QUALITY");
        return value != null && !value.isBlank() && !"0".equals(value);
    }

    private record CorpusCase(
            String id,
            String category,
            String expected,
            String note,
            CheckVersion version,
            List<String> mustMention
    ) {
    }

    private record CaseResult(
            CorpusCase corpusCase,
            String verdict,
            String summary,
            List<RiskFlag> riskFlags,
            String reasoning,
            String organizerComment,
            List<String> validationErrors,
            boolean fallbackUsed,
            long latencyMs,
            String error
    ) {
    }

    private record Settings(
            String model,
            String baseUrl,
            double temperature,
            int seed,
            int numPredict,
            boolean structured,
            int retries,
            Boolean think,
            int parallel,
            String label,
            String promptSuffix,
            Set<String> caseFilter,
            Set<String> categoryFilter,
            long timeoutSeconds
    ) {

        static Settings fromEnv() throws Exception {
            String model = env("AGENT_QUALITY_MODEL", "qwen2.5:14b");
            String baseUrl = env("AGENT_QUALITY_BASE_URL", "http://localhost:11434");
            double temperature = Double.parseDouble(env("AGENT_QUALITY_TEMPERATURE", "0"));
            int seed = Integer.parseInt(env("AGENT_QUALITY_SEED", "42"));
            int numPredict = Integer.parseInt(env("AGENT_QUALITY_NUM_PREDICT", "1024"));
            boolean structured = Boolean.parseBoolean(env("AGENT_QUALITY_STRUCTURED", "true"));
            int retries = Integer.parseInt(env("AGENT_QUALITY_RETRIES", "1"));
            String thinkRaw = env("AGENT_QUALITY_THINK", "");
            Boolean think = thinkRaw.isBlank() ? null : Boolean.valueOf(thinkRaw);
            int parallel = Integer.parseInt(env("AGENT_QUALITY_PARALLEL", "4"));
            String label = env("AGENT_QUALITY_LABEL", model.replace(':', '-') + "-" + System.currentTimeMillis());
            String promptFile = env("AGENT_QUALITY_PROMPT_FILE", "");
            String promptSuffix = promptFile.isBlank() ? null : Files.readString(Path.of(promptFile), StandardCharsets.UTF_8);
            Set<String> caseFilter = split(env("AGENT_QUALITY_CASES", ""));
            Set<String> categoryFilter = split(env("AGENT_QUALITY_CATEGORIES", ""));
            long timeoutSeconds = Long.parseLong(env("AGENT_QUALITY_TIMEOUT_SECONDS", "600"));
            return new Settings(model, baseUrl, temperature, seed, numPredict, structured, retries, think, parallel,
                    label, promptSuffix, caseFilter, categoryFilter, timeoutSeconds);
        }

        private static Set<String> split(String value) {
            if (value.isBlank()) {
                return Set.of();
            }
            return List.of(value.split(",")).stream()
                    .map(String::trim)
                    .filter(item -> !item.isEmpty())
                    .collect(Collectors.toSet());
        }

        private static String env(String name, String defaultValue) {
            String value = System.getenv(name);
            return value == null || value.isBlank() ? defaultValue : value.trim();
        }
    }

    /**
     * Копия {@link OllamaAgent} с поддержкой параметра {@code think} для моделей с режимом размышлений.
     * При {@code think == null} стенд использует боевой {@link OllamaAgent}.
     */
    private static final class ThinkAwareOllamaAgent implements ModerationAgent {

        private final RestClient restClient;
        private final String chatUrl;
        private final String model;
        private final AgentResponseJsonParser responseParser;
        private final AgentResponseValidator responseValidator;
        private final Object responseFormat;
        private final Map<String, Object> options;
        private final int retries;
        private final boolean think;

        private ThinkAwareOllamaAgent(
                RestClient restClient,
                String chatUrl,
                String model,
                AgentResponseJsonParser responseParser,
                AgentResponseValidator responseValidator,
                OllamaAgentSettings settings,
                boolean think
        ) {
            this.restClient = Objects.requireNonNull(restClient, "restClient");
            this.chatUrl = Objects.requireNonNull(chatUrl, "chatUrl");
            this.model = Objects.requireNonNull(model, "model");
            this.responseParser = Objects.requireNonNull(responseParser, "responseParser");
            this.responseValidator = Objects.requireNonNull(responseValidator, "responseValidator");
            this.responseFormat = settings.responseFormat();
            this.retries = settings.retries();
            this.options = Map.of(
                    "temperature", settings.temperature(),
                    "seed", settings.seed(),
                    "num_predict", settings.numPredict()
            );
            this.think = think;
        }

        @Override
        public AgentResponse assess(ModerationPrompt prompt) {
            Objects.requireNonNull(prompt, "prompt");
            AgentResponse response = request(prompt);
            AgentAssessment assessment = responseValidator.validate(response);
            int attemptsLeft = retries;
            while (attemptsLeft > 0 && assessment.fallbackUsed()) {
                response = request(withValidationFeedback(prompt));
                assessment = responseValidator.validate(response);
                attemptsLeft--;
            }
            return response;
        }

        private AgentResponse request(ModerationPrompt prompt) {
            try {
                ChatResponse response = restClient.post()
                        .uri(chatUrl)
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.APPLICATION_JSON)
                        .body(new ChatRequest(model, ChatMessage.forPrompt(prompt), false, responseFormat, options, think))
                        .retrieve()
                        .body(ChatResponse.class);
                if (response == null || response.message() == null) {
                    throw ModerationAgentException.unavailable("Ollama вернул пустой ответ");
                }
                return responseParser.parse(response.message().content());
            } catch (ModerationAgentException exception) {
                throw exception;
            } catch (RestClientException | IllegalStateException exception) {
                throw ModerationAgentException.unavailable("Ollama недоступен: " + exception.getMessage());
            }
        }

        private static ModerationPrompt withValidationFeedback(ModerationPrompt prompt) {
            return new ModerationPrompt(
                    prompt.systemPrompt()
                            + "\n\nПредыдущий ответ не прошёл проверку. Верни строго один JSON-объект по схеме: "
                            + "verdict ALLOW, DENY или REVIEW; непустые summary и reasoning; riskFlags — массив объектов "
                            + "с code и comment; для REVIEW заполни organizerComment.",
                    prompt.userPrompt()
            );
        }

        @JsonInclude(JsonInclude.Include.NON_NULL)
        private record ChatRequest(
                String model,
                List<ChatMessage> messages,
                boolean stream,
                Object format,
                Map<String, Object> options,
                Boolean think
        ) {
        }

        @com.fasterxml.jackson.annotation.JsonIgnoreProperties(ignoreUnknown = true)
        private record ChatResponse(ChatMessage message) {
        }
    }
}