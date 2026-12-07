package ru.kazan.citythanks.demo;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import ru.kazan.citythanks.event.api.EventApi;
import ru.kazan.citythanks.event.api.EventVersionView;
import ru.kazan.citythanks.event.api.EventView;

import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("demo")
class DemoDataSeederTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private EventApi eventApi;

    @Test
    void demoProfileContainsUsersEventsAndRewards() throws Exception {
        mockMvc.perform(get("/api/v1/auth/demo-users"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(5)));

        mockMvc.perform(get("/api/v1/catalog/events").header("X-Demo-User", "resident"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.verificationType == 'SURVEY')]", hasSize(1)))
                .andExpect(jsonPath("$[?(@.verificationType == 'QR')]", hasSize(2)))
                .andExpect(jsonPath("$[?(@.verificationType == 'SECRET_WORD')]", hasSize(1)))
                .andExpect(jsonPath("$[*].imageUrl", hasItem("https://cdn.example.com/events/demo-survey.jpg")));

        mockMvc.perform(get("/api/v1/rewards").header("X-Demo-User", "resident"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(4)))
                .andExpect(jsonPath("$.items[?(@.id == 'rew-1')].cost").value(25))
                .andExpect(jsonPath("$.items[?(@.id == 'rew-1')].stock").value(10))
                .andExpect(jsonPath("$.items[?(@.id == 'rew-3')].stock").value(0))
                .andExpect(jsonPath("$.items[?(@.id == 'rew-4')].cost").value(500));

        mockMvc.perform(get("/api/v1/me/ledger").header("X-Demo-User", "resident"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balance").value(25))
                .andExpect(jsonPath("$.entries", hasSize(2)))
                .andExpect(jsonPath("$.entries[?(@.amount == 20)]", hasSize(1)))
                .andExpect(jsonPath("$.entries[?(@.amount == 5)]", hasSize(1)));

        mockMvc.perform(get("/api/v1/me/participations").header("X-Demo-User", "resident"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.participations", hasSize(2)))
                .andExpect(jsonPath("$.participations[?(@.eventTitle == 'Субботник на набережной Казанки')]",
                        hasSize(1)))
                .andExpect(jsonPath("$.participations[?(@.eventTitle == 'Опрос о велодорожках')]", hasSize(1)));

        mockMvc.perform(get("/api/v1/moderation/events").param("includeFinished", "true")
                        .header("X-Demo-User", "moderator"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.currentVersionData.title == 'Демо-заявка на проверку')]", hasSize(1)))
                .andExpect(jsonPath("$[?(@.currentVersionData.title == 'Демо-заявка, допущенная ИИ')].agentNoIssues")
                        .value(true))
                .andExpect(jsonPath("$[?(@.currentVersionData.title == 'Демо-нарушение правил')]", hasSize(1)))
                .andExpect(jsonPath("$[?(@.currentVersionData.title == 'Демо-опрос о благоустройстве')].isNew")
                        .value(false));

        mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk());
    }

    @Test
    void demoProfileContainsEventPreparedForManualModeration() throws Exception {
        String eventId = eventIdByTitle("Субботник «Чистый берег»");

        mockMvc.perform(get("/api/v1/moderation/events")
                        .header("X-Demo-User", "moderator"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.currentVersionData.title == 'Субботник «Чистый берег»' && @.isChanged == true)]",
                        hasSize(1)));

        mockMvc.perform(get("/api/v1/moderation/events/{id}", eventId)
                        .header("X-Demo-User", "moderator"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.currentVersion").value(2))
                .andExpect(jsonPath("$.bucket").value("NEW"))
                .andExpect(jsonPath("$.agentNoIssues").value(true))
                .andExpect(jsonPath("$.currentVersionData.title").value("Субботник «Чистый берег»"))
                .andExpect(jsonPath("$.versionHistory", hasSize(2)))
                .andExpect(jsonPath("$.decisionHistory", hasSize(3)))
                .andExpect(jsonPath("$.decisionHistory[?(@.source == 'MODERATOR' && @.verdict == 'REVIEW')]",
                        hasSize(1)));

        mockMvc.perform(get("/api/v1/moderation/events/{id}/diff", eventId)
                        .header("X-Demo-User", "moderator"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fromVersion").value(1))
                .andExpect(jsonPath("$.toVersion").value(2))
                .andExpect(jsonPath("$.changes[?(@.field == 'title')]", hasSize(1)))
                .andExpect(jsonPath("$.changes[?(@.field == 'description')]", hasSize(1)));

        mockMvc.perform(get("/api/v1/organizer/events/{id}", eventId)
                        .header("X-Demo-User", "organizer"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PENDING_MODERATION"))
                .andExpect(jsonPath("$.currentVersion").value(2));
    }

    private String eventIdByTitle(String title) {
        for (EventView event : eventApi.findByOrganizer("organizer")) {
            String currentTitle = eventApi.findVersion(event.id(), event.currentVersion())
                    .map(EventVersionView::title)
                    .orElse("");
            if (title.equals(currentTitle)) {
                return event.id();
            }
        }
        throw new IllegalStateException("Демо-мероприятие не найдено: " + title);
    }
}
