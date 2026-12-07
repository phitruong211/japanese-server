package com.japaneselearning.japanese_learning_api.auth;

import com.japaneselearning.japanese_learning_api.common.ApiException;
import com.japaneselearning.japanese_learning_api.repository.UserSettingsRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

@SpringBootTest(properties = {
        "spring.config.import=",
        "spring.datasource.url=jdbc:h2:mem:discord-auth-tests;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa", "spring.datasource.password=",
        "spring.jpa.hibernate.ddl-auto=create-drop", "spring.flyway.enabled=false"
})
@Transactional
class DiscordAuthIntegrationTest {
    @Autowired AuthService authService;
    @Autowired UserSettingsRepository settings;
    @MockitoBean DiscordOAuthClient discord;

    private String discordId() { return String.valueOf(100_000_000_000_000_000L + System.nanoTime() % 1_000_000_000L); }
    private AuthDtos.DiscordLoginRequest login(boolean create) { return new AuthDtos.DiscordLoginRequest("code", create, "test"); }

    @Test
    void unlinkedDiscordUserIsNotSignedInUntilTheyChooseToCreateAnAccount() {
        String id = discordId();
        when(discord.exchange("code")).thenReturn(new DiscordOAuthClient.DiscordIdentity(id, "Phi"));

        assertThatThrownBy(() -> authService.loginWithDiscord(login(false)))
                .isInstanceOf(ApiException.class).extracting(ex -> ((ApiException) ex).code()).isEqualTo("DISCORD_NOT_LINKED");

        AuthDtos.AuthResponse created = authService.loginWithDiscord(login(true));
        assertThat(created.user().discordLinked()).isTrue();
        assertThat(created.user().displayName()).isEqualTo("Phi");
        assertThat(settings.findById(created.user().id()).orElseThrow().getDiscordUserId()).isEqualTo(id);
        assertThat(authService.loginWithDiscord(login(false)).user().id()).isEqualTo(created.user().id());
        assertThat(authService.loginWithDiscord(login(true)).user().id()).as("create never duplicates").isEqualTo(created.user().id());
    }

    @Test
    void existingAccountLinksDiscordAndThenSignsInWithIt() {
        String id = discordId();
        AuthDtos.AuthResponse account = authService.register(new AuthDtos.RegisterRequest("dl-" + id + "@example.com", "TestPassword123!", "Owner", "test"));
        settings.findById(account.user().id()).orElseThrow().setDiscordUserId("999999999999999999");
        when(discord.exchange("code")).thenReturn(new DiscordOAuthClient.DiscordIdentity(id, "Phi"));

        assertThat(authService.linkDiscord(account.user().id(), "code").discordLinked()).isTrue();
        assertThat(settings.findById(account.user().id()).orElseThrow().getDiscordUserId()).as("verified ID replaces typed one").isEqualTo(id);
        assertThat(authService.loginWithDiscord(login(false)).user().id()).isEqualTo(account.user().id());
    }

    @Test
    void discordIdentityCannotBeLinkedToTwoAccounts() {
        String id = discordId();
        when(discord.exchange("code")).thenReturn(new DiscordOAuthClient.DiscordIdentity(id, "Phi"));
        authService.loginWithDiscord(login(true));
        AuthDtos.AuthResponse other = authService.register(new AuthDtos.RegisterRequest("do-" + id + "@example.com", "TestPassword123!", "Other", "test"));

        assertThatThrownBy(() -> authService.linkDiscord(other.user().id(), "code"))
                .isInstanceOf(ApiException.class).extracting(ex -> ((ApiException) ex).code()).isEqualTo("DISCORD_ALREADY_LINKED");
    }

    @Test
    void clientRejectsWhenNotConfigured() {
        assertThatThrownBy(() -> new DiscordOAuthClient("", "", new ObjectMapper()).exchange("x"))
                .isInstanceOf(ApiException.class).extracting(ex -> ((ApiException) ex).code()).isEqualTo("DISCORD_DISABLED");
    }
}
