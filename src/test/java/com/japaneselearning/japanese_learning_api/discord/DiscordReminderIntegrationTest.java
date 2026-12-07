package com.japaneselearning.japanese_learning_api.discord;

import com.japaneselearning.japanese_learning_api.auth.AuthDtos;
import com.japaneselearning.japanese_learning_api.auth.AuthService;
import com.japaneselearning.japanese_learning_api.user.UserSettingsController;
import com.japaneselearning.japanese_learning_api.user.UserSettingsDtos;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = {
        "spring.config.import=", "spring.datasource.url=jdbc:h2:mem:discord-tests;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver", "spring.datasource.username=sa", "spring.datasource.password=",
        "spring.jpa.hibernate.ddl-auto=create-drop", "spring.flyway.enabled=false"
})
class DiscordReminderIntegrationTest {
    @Autowired AuthService auth;
    @Autowired UserSettingsController controller;
    @Autowired DiscordReminder reminder;
    @Autowired Validator validator;

    @Test @Transactional void linkedUserWithoutStudyIsListedAndUnlinkRemovesThem() {
        var account = auth.register(new AuthDtos.RegisterRequest("discord@example.com", "TestPassword123!", "Discord", "test"));
        var principal = new TestingAuthenticationToken(account.user().id().toString(), "", "ROLE_USER");
        assertThat(controller.get(principal).discordUserId()).isEmpty();

        assertThat(controller.update(principal, link("123456789012345678")).discordUserId()).isEqualTo("123456789012345678");
        assertThat(reminder.statuses(Instant.now())).containsExactly(new DiscordReminder.Status("123456789012345678", 0, 0));

        controller.update(principal, link(""));
        assertThat(reminder.statuses(Instant.now())).isEmpty();
    }

    @Test void onlyDiscordSnowflakesAreAccepted() {
        assertThat(validator.validate(link("abc"))).isNotEmpty();
        assertThat(validator.validate(link("123"))).isNotEmpty();
        assertThat(validator.validate(link("123456789012345678"))).isEmpty();
    }

    @Test void calloutTagsOnlyUnfinishedPeople() {
        String msg = DiscordReminder.callout(List.of(
                new DiscordReminder.Status("111111111111111111", 30, 0),
                new DiscordReminder.Status("222222222222222222", 12, 5),
                new DiscordReminder.Status("333333333333333333", 30, 4)), 30, "https://app/decks");
        assertThat(msg).doesNotContain("<@111111111111111111>")
                .contains("<@222222222222222222> mới học 12/30 từ mới, còn 5 thẻ chưa ôn")
                .contains("<@333333333333333333> còn 4 thẻ chưa ôn");
        assertThat(DiscordReminder.callout(List.of(new DiscordReminder.Status("1", 30, 0)), 30, "x")).startsWith("🎉");
        assertThat(DiscordReminder.callout(List.of(), 30, "x")).isNull();
    }

    private static UserSettingsDtos.UpdateRequest link(String id) {
        return new UserSettingsDtos.UpdateRequest(null, null, null, null, null, null, null, null, null, null, null, null, null, id);
    }
}
