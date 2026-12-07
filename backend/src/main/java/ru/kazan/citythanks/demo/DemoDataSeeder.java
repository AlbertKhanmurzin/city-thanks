package ru.kazan.citythanks.demo;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import ru.kazan.citythanks.event.api.EventService;
import ru.kazan.citythanks.event.domain.EventVersionDraft;
import ru.kazan.citythanks.event.domain.QuestionType;
import ru.kazan.citythanks.event.domain.SurveyOption;
import ru.kazan.citythanks.event.domain.SurveyQuestion;
import ru.kazan.citythanks.event.domain.VerificationType;
import ru.kazan.citythanks.moderation.api.ModerationApi;
import ru.kazan.citythanks.moderation.api.ModerationStatus;
import ru.kazan.citythanks.moderation.api.ModeratorDecisionCommand;
import ru.kazan.citythanks.moderation.api.ModeratorDecisionService;
import ru.kazan.citythanks.participation.api.QrTokenService;
import ru.kazan.citythanks.participation.domain.Participation;
import ru.kazan.citythanks.participation.domain.ParticipationStatus;
import ru.kazan.citythanks.participation.domain.SurveyAnswer;
import ru.kazan.citythanks.participation.domain.port.ParticipationRepository;
import ru.kazan.citythanks.reward.domain.LedgerEntry;
import ru.kazan.citythanks.reward.domain.LedgerEntryType;
import ru.kazan.citythanks.reward.domain.Reward;
import ru.kazan.citythanks.reward.domain.RewardType;
import ru.kazan.citythanks.reward.domain.port.LedgerRepository;
import ru.kazan.citythanks.reward.domain.port.PromoCodePoolRepository;
import ru.kazan.citythanks.reward.domain.port.RewardRepository;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Демо-данные для профиля demo: мероприятия в разных статусах модерации и каталог наград.
 */
@Component
@Profile("demo")
public class DemoDataSeeder implements ApplicationRunner {

    private static final String ORGANIZER = "organizer";
    private static final String MODERATOR = "moderator";
    private static final String RESIDENT = "resident";
    private static final String HISTORY_ORGANIZER = "city";
    private static final String IMAGE_SURVEY = "https://cdn.example.com/events/demo-survey.jpg";
    private static final String IMAGE_QR = "https://cdn.example.com/events/demo-cleanup.jpg";
    private static final String IMAGE_SECRET = "https://cdn.example.com/events/demo-secret.jpg";

    private final EventService eventService;
    private final ModerationApi moderationApi;
    private final ModeratorDecisionService moderatorDecisionService;
    private final RewardRepository rewardRepository;
    private final PromoCodePoolRepository promoCodePoolRepository;
    private final ParticipationRepository participationRepository;
    private final LedgerRepository ledgerRepository;
    private final QrTokenService qrTokenService;
    private final Clock clock;
    private final Duration statusTimeout;

    public DemoDataSeeder(
            EventService eventService,
            ModerationApi moderationApi,
            ModeratorDecisionService moderatorDecisionService,
            RewardRepository rewardRepository,
            PromoCodePoolRepository promoCodePoolRepository,
            ParticipationRepository participationRepository,
            LedgerRepository ledgerRepository,
            QrTokenService qrTokenService,
            Clock clock,
            @Value("${moderation.demo.seed-timeout:5s}") Duration statusTimeout
    ) {
        if (statusTimeout == null || statusTimeout.isZero() || statusTimeout.isNegative()) {
            throw new IllegalArgumentException("moderation.demo.seed-timeout должен быть положительным");
        }
        this.eventService = eventService;
        this.moderationApi = moderationApi;
        this.moderatorDecisionService = moderatorDecisionService;
        this.rewardRepository = rewardRepository;
        this.promoCodePoolRepository = promoCodePoolRepository;
        this.participationRepository = participationRepository;
        this.ledgerRepository = ledgerRepository;
        this.qrTokenService = qrTokenService;
        this.clock = clock;
        this.statusTimeout = statusTimeout;
    }

    @Override
    public void run(ApplicationArguments args) {
        seedRewards();
        if (!eventService.findByOrganizer(ORGANIZER).isEmpty()) {
            return;
        }
        seedEvents();
        seedResidentHistory();
    }

    private void seedRewards() {
        if (!rewardRepository.findAll().isEmpty()) {
            return;
        }
        rewardRepository.save(new Reward(
                "rew-1",
                "Промокод в кофейню",
                RewardType.PROMO_CODE,
                25,
                10,
                "Кофе на выбор в партнёрской кофейне"
        ));
        List<String> codes = new ArrayList<>();
        for (int index = 1; index <= 10; index++) {
            codes.add("KZN-COFFEE-" + String.format(Locale.ROOT, "%02d", index));
        }
        promoCodePoolRepository.addCodes("rew-1", codes);
        rewardRepository.save(new Reward(
                "rew-2",
                "Сертификат на мастер-класс",
                RewardType.CERTIFICATE,
                50,
                5,
                "Мастер-класс от городской школы ремёсел"
        ));
        rewardRepository.save(new Reward(
                "rew-3",
                "Награда с нулевым остатком",
                RewardType.PROMO_CODE,
                10,
                0,
                "Демонстрация ошибки «Награда закончилась»"
        ));
        rewardRepository.save(new Reward(
                "rew-4",
                "Дорогая награда",
                RewardType.CERTIFICATE,
                500,
                2,
                "Демонстрация нехватки баллов"
        ));
    }

    private void seedEvents() {
        Instant now = clock.instant();

        String surveyId = createEvent(new EventVersionDraft(
                "Демо-опрос о благоустройстве",
                "Сквер, в котором хочется гулять: расскажите, что обновить в первую очередь. "
                        + "Освещение, скамейки, дорожки или клумбы — ваш голос попадёт в план благоустройства района. "
                        + "Опрос займёт пару минут, а за участие мы начислим 5 баллов. "
                        + "Обменяйте их на кофе или мастер-класс в каталоге наград.",
                IMAGE_SURVEY,
                5,
                now.minusSeconds(120),
                now.plus(Duration.ofDays(7)),
                VerificationType.SURVEY,
                List.of(
                        new SurveyQuestion(
                                "q1",
                                "Что нужно обновить в первую очередь?",
                                QuestionType.SINGLE_CHOICE,
                                List.of(
                                        new SurveyOption("opt1", "Освещение"),
                                        new SurveyOption("opt2", "Скамейки")
                                ),
                                true
                        ),
                        new SurveyQuestion(
                                "q2",
                                "Что ещё важно?",
                                QuestionType.MULTI_CHOICE,
                                List.of(
                                        new SurveyOption("opt3", "Дорожки"),
                                        new SurveyOption("opt4", "Клумбы")
                                ),
                                false
                        )
                ),
                null,
                null
        ));
        publish(surveyId);

        String qrActiveId = createEvent(new EventVersionDraft(
                "Демо-субботник walk-in",
                "Городской субботник без записи: приходите всей семьёй и присоединяйтесь в любой момент. "
                        + "Собираемся у главного входа в парк — перчатки, мешки и грабли выдадим на месте. "
                        + "Вместе уберём дорожки и клумбы, а после работы устроим чай на свежем воздухе. "
                        + "Отсканируйте QR-код у организатора и получите 25 баллов.",
                IMAGE_QR,
                25,
                now.minusSeconds(120),
                now.plus(Duration.ofDays(7)),
                VerificationType.QR,
                null,
                10,
                null
        ));
        publish(qrActiveId);
        qrTokenService.generate(qrActiveId, ORGANIZER);

        String qrUpcomingId = createEvent(new EventVersionDraft(
                "Демо-субботник по записи",
                "Проведите выходной с пользой для города: записывайтесь на уборку набережной. "
                        + "Вместе приведём в порядок зону отдыха и соберём мусор, чтобы прогулки у воды стали приятнее. "
                        + "Мест немного, поэтому запись открыта заранее. "
                        + "Возьмите удобную обувь и воду — инвентарь и перчатки выдадим на месте. "
                        + "За участие начислим 25 баллов.",
                IMAGE_QR,
                25,
                now.plus(Duration.ofMinutes(10)),
                now.plus(Duration.ofDays(7)),
                VerificationType.QR,
                null,
                10,
                null
        ));
        publish(qrUpcomingId);
        qrTokenService.generate(qrUpcomingId, ORGANIZER);

        String secretWordId = createEvent(new EventVersionDraft(
                "Демо-секретное слово",
                "Разгадайте секретное слово и получите баллы за внимательность. "
                        + "Найдите стенд «Город говорит спасибо», узнайте слово у ведущего и введите его в сервисе. "
                        + "Подсказка: слово связано с нашим городом. "
                        + "За правильный ответ начислим 5 баллов — обменяйте их на награды в каталоге.",
                IMAGE_SECRET,
                5,
                now.minusSeconds(120),
                now.plus(Duration.ofDays(7)),
                VerificationType.SECRET_WORD,
                null,
                20,
                "КАЗАНЬ"
        ));
        publish(secretWordId);

        String reviewId = createEvent(new EventVersionDraft(
                "Демо-заявка на проверку",
                "Описание требует уточнения. [MOCK:REVIEW]",
                null,
                10,
                now.plus(Duration.ofDays(1)),
                now.plus(Duration.ofDays(2)),
                VerificationType.QR,
                null,
                10,
                null
        ));
        ensureReviewSample(reviewId);

        seedManualModerationEvent();

        String pendingId = createEvent(new EventVersionDraft(
                "Демо-заявка, допущенная ИИ",
                "Типовая заявка, ожидает решения модератора.",
                null,
                10,
                now.plus(Duration.ofDays(1)),
                now.plus(Duration.ofDays(2)),
                VerificationType.QR,
                null,
                10,
                null
        ));
        awaitSettled(pendingId);

        String deniedId = createEvent(new EventVersionDraft(
                "Демо-нарушение правил",
                "Описание не соответствует правилам. [MOCK:DENY]",
                null,
                10,
                now.plus(Duration.ofDays(1)),
                now.plus(Duration.ofDays(2)),
                VerificationType.QR,
                null,
                10,
                null
        ));
        ensureDeniedSample(deniedId);
    }

    /**
     * Заявка с историей для ручного теста: модератор вернул неполную версию,
     * организатор уточнил описание, и исправленная версия ждёт решения.
     */
    private void seedManualModerationEvent() {
        Instant startsAt = clock.instant().plus(Duration.ofDays(2));
        Instant endsAt = startsAt.plus(Duration.ofHours(3));
        String eventId = createEvent(new EventVersionDraft(
                "Субботник на набережной",
                "Поможем набережной после выходных: уберём мусор и приведём территорию в порядок. "
                        + "Участникам начислим 25 баллов.",
                null,
                25,
                startsAt,
                endsAt,
                VerificationType.QR,
                null,
                20,
                null
        ));

        awaitSettled(eventId);
        moderatorDecisionService.decide(
                eventId,
                MODERATOR,
                new ModeratorDecisionCommand(
                        1,
                        "REVIEW",
                        null,
                        "Укажите точку сбора, условия выдачи инвентаря и что взять с собой.",
                        null
                )
        );

        eventService.editEvent(eventId, ORGANIZER, new EventVersionDraft(
                "Субботник «Чистый берег»",
                "Встречаемся у главного входа в парк Горького. Вместе уберём берег Казанки, "
                        + "рассортируем мусор и посадим цветы. Перчатки, мешки и инвентарь выдадим на месте; "
                        + "возьмите воду и удобную обувь. За участие начислим 25 баллов.",
                IMAGE_QR,
                25,
                startsAt,
                endsAt,
                VerificationType.QR,
                null,
                20,
                null
        ));
        awaitSettled(eventId);
    }

    /**
     * Прошлые мероприятия Айгуль: баланс и история участий для демонстрации кабинета.
     * События уже завершены, поэтому в каталог не попадают; нужны только для истории.
     */
    private void seedResidentHistory() {
        Instant now = clock.instant();

        Instant cleanupStart = now.minus(Duration.ofDays(14));
        String cleanupId = createPastEvent(new EventVersionDraft(
                "Субботник на набережной Казанки",
                "Большой субботник на набережной: вместе убрали зону отдыха, привели в порядок дорожки "
                        + "и сделали прогулки у воды приятнее. Спасибо всем, кто вышел помочь городу!",
                IMAGE_QR,
                20,
                cleanupStart,
                cleanupStart.plus(Duration.ofHours(3)),
                VerificationType.QR,
                null,
                20,
                null
        ));
        seedParticipation(cleanupId, 20, cleanupStart.plus(Duration.ofMinutes(40)), List.of());

        Instant surveyStart = now.minus(Duration.ofDays(7));
        String surveyId = createPastEvent(new EventVersionDraft(
                "Опрос о велодорожках",
                "Городской опрос о новых велодорожках: жители рассказали, где нужны удобные маршруты "
                        + "для велосипедов и самокатов. Ваши ответы помогут сделать передвижение по городу безопаснее.",
                IMAGE_SURVEY,
                5,
                surveyStart,
                surveyStart.plus(Duration.ofHours(2)),
                VerificationType.SURVEY,
                List.of(
                        new SurveyQuestion(
                                "history-q1",
                                "Где в первую очередь нужна велодорожка?",
                                QuestionType.SINGLE_CHOICE,
                                List.of(
                                        new SurveyOption("history-opt1", "Набережная"),
                                        new SurveyOption("history-opt2", "Парк Победы")
                                ),
                                true
                        )
                ),
                null,
                null
        ));
        seedParticipation(
                surveyId,
                5,
                surveyStart.plus(Duration.ofMinutes(30)),
                List.of(new SurveyAnswer("history-q1", List.of("history-opt1")))
        );
    }

    private String createPastEvent(EventVersionDraft draft) {
        return eventService.createEvent(draft, HISTORY_ORGANIZER).event().id();
    }

    private void seedParticipation(
            String eventId,
            int points,
            Instant occurredAt,
            List<SurveyAnswer> answers
    ) {
        String participationId = "history-part-" + eventId;
        participationRepository.create(new Participation(
                participationId,
                eventId,
                RESIDENT,
                1,
                ParticipationStatus.AUTO_ACCEPTED,
                answers,
                occurredAt
        ));
        ledgerRepository.appendIfAbsent(new LedgerEntry(
                "history-led-" + eventId,
                RESIDENT,
                LedgerEntryType.ACCRUAL,
                points,
                eventId,
                null,
                participationId,
                "accrual:" + eventId + ":" + RESIDENT,
                occurredAt
        ));
    }

    private String createEvent(EventVersionDraft draft) {
        EventService.OwnedEvent created = eventService.createEvent(draft, ORGANIZER);
        String eventId = created.event().id();
        moderationApi.startModeration(eventId, created.event().currentVersion());
        return eventId;
    }

    /**
     * Демо-событие публикуется сразу после любого решения агента: с реальной моделью
     * вердикт может отличаться от mock, но модератор всё равно может разрешить публикацию.
     */
    private void publish(String eventId) {
        awaitSettled(eventId);
        moderatorDecisionService.decide(
                eventId,
                MODERATOR,
                new ModeratorDecisionCommand(1, "ALLOW", null, null, null)
        );
    }

    private void ensureReviewSample(String eventId) {
        if (awaitSettled(eventId) != ModerationStatus.NEEDS_REVISION) {
            moderatorDecisionService.decide(
                    eventId,
                    MODERATOR,
                    new ModeratorDecisionCommand(
                            1,
                            "REVIEW",
                            null,
                            "Уточните описание мероприятия и отправьте его на повторную проверку.",
                            null
                    )
            );
        }
    }

    private void ensureDeniedSample(String eventId) {
        if (awaitSettled(eventId) != ModerationStatus.DENIED) {
            moderatorDecisionService.decide(
                    eventId,
                    MODERATOR,
                    new ModeratorDecisionCommand(
                            1,
                            "DENY",
                            "Описание не соответствует правилам публикации мероприятий.",
                            null,
                            null
                    )
            );
        }
    }

    private ModerationStatus awaitSettled(String eventId) {
        long deadline = System.nanoTime() + statusTimeout.toNanos();
        ModerationStatus last = null;
        while (System.nanoTime() < deadline) {
            last = moderationApi.getInfo(eventId, 1).status();
            if (last != ModerationStatus.CHECKING) {
                return last;
            }
            try {
                Thread.sleep(10);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Прервано ожидание статуса демо-мероприятия", exception);
            }
        }
        throw new IllegalStateException(
                "Демо-мероприятие " + eventId + " не завершило проверку за "
                        + statusTimeout.toSeconds() + " c, последний статус: " + last);
    }
}
