package com.japaneselearning.japanese_learning_api.admin;

import com.japaneselearning.japanese_learning_api.deck.DeckDtos;
import com.japaneselearning.japanese_learning_api.deck.DeckService;
import com.japaneselearning.japanese_learning_api.learning.BuiltInReviewLog;
import com.japaneselearning.japanese_learning_api.model.DomainTypes;
import com.japaneselearning.japanese_learning_api.model.User;
import com.japaneselearning.japanese_learning_api.repository.DeckRepository;
import com.japaneselearning.japanese_learning_api.repository.UserRepository;
import com.japaneselearning.japanese_learning_api.security.JwtService;
import com.jayway.jsonpath.JsonPath;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
    "spring.config.import=", "spring.datasource.url=jdbc:h2:mem:admin-tests;MODE=MySQL;DB_CLOSE_DELAY=-1",
    "spring.datasource.driver-class-name=org.h2.Driver", "spring.datasource.username=sa", "spring.datasource.password=",
    "spring.jpa.hibernate.ddl-auto=create-drop", "spring.flyway.enabled=false"
})
@AutoConfigureMockMvc
class AdminIntegrationTest extends com.japaneselearning.japanese_learning_api.MySqlVerification {
    @Autowired MockMvc mvc;
    @Autowired UserRepository users;
    @Autowired DeckRepository decks;
    @Autowired DeckService deckService;
    @Autowired JwtService jwt;
    @Autowired EntityManager em;
    @Autowired PlatformTransactionManager transactions;

    private User user(String name, DomainTypes.Role role) {
        var u = new User(); u.setId(UUID.randomUUID()); u.setEmail(u.getId() + "@admin.test"); u.setDisplayName(name); u.setPasswordHash("x"); u.setRole(role);
        return users.saveAndFlush(u);
    }
    private String bearer(User u) { return "Bearer " + jwt.createAccessToken(u); }
    private void review(User u, String rating, Instant at) {
        new TransactionTemplate(transactions).executeWithoutResult(s -> {
            var log = new BuiltInReviewLog();
            log.setId(UUID.randomUUID()); log.setUserId(u.getId()); log.setRequestId(UUID.randomUUID()); log.setCardId("v-1"); log.setDeckType("vocabulary");
            log.setRating(rating); log.setReviewedAt(at); log.setTelemetry("{}"); log.setResultCard("{}");
            em.persist(log);
        });
    }
    private void visit(String visitor, User u, String section) throws Exception {
        var request = post("/api/v1/events/visit").contentType(MediaType.APPLICATION_JSON)
                .content("{\"visitorId\":\"" + visitor + "\",\"section\":\"" + section + "\"}").with(r -> { r.setRemoteAddr("10.9." + (int) (Math.random() * 250) + ".1"); return r; });
        if (u != null) request.header("Authorization", bearer(u));
        mvc.perform(request).andExpect(status().isNoContent());
    }

    @Test
    void onlyAdminsReachTheDashboard() throws Exception {
        mvc.perform(get("/api/v1/admin/overview")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/admin/overview").header("Authorization", bearer(user("Học viên", DomainTypes.Role.USER)))).andExpect(status().isForbidden());
        // A token minted while the user was admin stops working once the database says otherwise.
        var demoted = user("Cựu admin", DomainTypes.Role.ADMIN);
        String token = bearer(demoted);
        demoted.setRole(DomainTypes.Role.USER); users.saveAndFlush(demoted);
        mvc.perform(get("/api/v1/admin/users").header("Authorization", token)).andExpect(status().isForbidden());
    }

    @Test
    void overviewCountsGuestsMembersAndReviews() throws Exception {
        var admin = user("Quản trị", DomainTypes.Role.ADMIN);
        var learner = user("Chăm học", DomainTypes.Role.USER);
        String guest = UUID.randomUUID().toString();
        visit(guest, null, "today");
        visit(guest, null, "shared/0f8c2a7e-1111-2222-3333-444455556666");
        visit(UUID.randomUUID().toString(), learner, "decks");
        review(learner, "GOOD", Instant.now());
        review(learner, "AGAIN", Instant.now());
        review(learner, "EASY", Instant.now().minus(1, ChronoUnit.DAYS));

        var body = mvc.perform(get("/api/v1/admin/overview?days=7").header("Authorization", bearer(admin)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat((Integer) JsonPath.read(body, "$.daily.length()")).isEqualTo(7);
        assertThat(((Number) JsonPath.read(body, "$.totals.guestVisitors")).longValue()).isGreaterThanOrEqualTo(1);
        assertThat(((Number) JsonPath.read(body, "$.totals.memberVisitors")).longValue()).isGreaterThanOrEqualTo(1);
        assertThat(((Number) JsonPath.read(body, "$.totals.reviews")).longValue()).isGreaterThanOrEqualTo(3);
        List<String> sections = JsonPath.read(body, "$.sections[*].key");
        assertThat(sections).contains("today", "decks", "other").noneMatch(s -> s.contains("0f8c2a7e"));
        long hours = ((List<Number>) JsonPath.read(body, "$.hours")).stream().mapToLong(Number::longValue).sum();
        long weekdays = ((List<Number>) JsonPath.read(body, "$.weekdays")).stream().mapToLong(Number::longValue).sum();
        assertThat(hours).isEqualTo(weekdays).isGreaterThanOrEqualTo(3);
        List<String> top = JsonPath.read(body, "$.topLearners[*].displayName");
        assertThat(top).contains("Chăm học");

        var detail = mvc.perform(get("/api/v1/admin/users/" + learner.getId()).header("Authorization", bearer(admin)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat((Integer) JsonPath.read(detail, "$.streak")).isEqualTo(2);
        assertThat((Integer) JsonPath.read(detail, "$.activeDays30")).isEqualTo(2);
        assertThat(((Number) JsonPath.read(detail, "$.user.reviews30")).longValue()).isEqualTo(3);
        assertThat((Double) JsonPath.read(detail, "$.user.retention30")).isCloseTo(2 / 3.0, org.assertj.core.data.Offset.offset(0.001));
        assertThat(((Number) JsonPath.read(detail, "$.visits30")).longValue()).isEqualTo(1);
    }

    @Test
    void visitBeaconRejectsBadVisitorIds() throws Exception {
        mvc.perform(post("/api/v1/events/visit").contentType(MediaType.APPLICATION_JSON).content("{\"visitorId\":\"nope\",\"section\":\"today\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void adminLocksUsersButNotThemselves() throws Exception {
        var admin = user("Quản trị", DomainTypes.Role.ADMIN);
        var target = user("Spam", DomainTypes.Role.USER);
        mvc.perform(patch("/api/v1/admin/users/" + target.getId()).header("Authorization", bearer(admin)).contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"LOCKED\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("LOCKED"));
        assertThat(users.findById(target.getId()).orElseThrow().getStatus()).isEqualTo(DomainTypes.UserStatus.LOCKED);
        mvc.perform(patch("/api/v1/admin/users/" + admin.getId()).header("Authorization", bearer(admin)).contentType(MediaType.APPLICATION_JSON).content("{\"role\":\"USER\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(patch("/api/v1/admin/users/" + target.getId()).header("Authorization", bearer(admin)).contentType(MediaType.APPLICATION_JSON).content("{\"role\":\"ROOT\"}"))
                .andExpect(status().isBadRequest());
        for (String sort : List.of("recent", "login", "name"))
            mvc.perform(get("/api/v1/admin/users?sort=" + sort + "&query=spam").header("Authorization", bearer(admin)))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.users[0].displayName").value("Spam"));
    }

    @Test
    void adminListsUnlistsAndDeletesDecks() throws Exception {
        var admin = user("Quản trị", DomainTypes.Role.ADMIN);
        var owner = user("Chủ bộ", DomainTypes.Role.USER);
        var cards = List.of(new DeckDtos.CardRequest("猫", "con mèo", null, null, DomainTypes.CardKind.VOCABULARY, 0, null, null, null));
        var deck = deckService.create(owner.getId(), new DeckDtos.CreateDeckRequest("Bộ quản trị " + owner.getId(), null, DomainTypes.SourceType.IMPORT, "f.csv", "CSV", null, null, cards, "IMPORT", null, null, List.of()));
        new TransactionTemplate(transactions).executeWithoutResult(s -> { var d = decks.findById(deck.deck().id()).orElseThrow(); d.setVisibility(DomainTypes.Visibility.PUBLIC); d.setPublishedAt(Instant.now()); d.setShareToken(UUID.randomUUID().toString()); });

        var list = mvc.perform(get("/api/v1/admin/decks?filter=public&query=" + owner.getId()).header("Authorization", bearer(admin)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat((Integer) JsonPath.read(list, "$.total")).isEqualTo(1);
        mvc.perform(post("/api/v1/admin/decks/" + deck.deck().id() + "/unlist").header("Authorization", bearer(admin))).andExpect(status().isNoContent());
        var unlisted = decks.findById(deck.deck().id()).orElseThrow();
        assertThat(unlisted.getVisibility()).isEqualTo(DomainTypes.Visibility.PRIVATE);
        assertThat(unlisted.getShareToken()).isNotNull();
        mvc.perform(delete("/api/v1/admin/decks/" + deck.deck().id()).header("Authorization", bearer(admin))).andExpect(status().isNoContent());
        var deleted = decks.findById(deck.deck().id()).orElseThrow();
        assertThat(deleted.getDeletedAt()).isNotNull();
        assertThat(deleted.getShareToken()).isNull();
        mvc.perform(get("/api/v1/admin/decks?filter=bogus").header("Authorization", bearer(admin))).andExpect(status().isBadRequest());
    }

    @Test
    void bootstrapPromotesOnlyExistingAccounts() {
        var owner = user("Chủ app", DomainTypes.Role.USER);
        // Spring runs the bean inside its @Transactional proxy; a hand-made instance needs the same transaction.
        new TransactionTemplate(transactions).executeWithoutResult(s -> new AdminBootstrap(users, " " + owner.getEmail().toUpperCase() + ", ghost@nowhere.test").run(null));
        assertThat(users.findById(owner.getId()).orElseThrow().getRole()).isEqualTo(DomainTypes.Role.ADMIN);
        assertThat(users.existsByEmailIgnoreCase("ghost@nowhere.test")).isFalse();
    }
}
