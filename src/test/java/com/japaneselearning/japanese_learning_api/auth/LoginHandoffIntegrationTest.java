package com.japaneselearning.japanese_learning_api.auth;

import com.japaneselearning.japanese_learning_api.common.ApiException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.TestingAuthenticationToken;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(properties = {
        "spring.config.import=",
        "spring.datasource.url=jdbc:h2:mem:handoff-tests;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa", "spring.datasource.password=",
        "spring.jpa.hibernate.ddl-auto=create-drop", "spring.flyway.enabled=false"
})
class LoginHandoffIntegrationTest {
    @Autowired LoginHandoffController controller;
    @Autowired AuthService authService;

    @Test
    void approvedCodeGivesTheActivityTheWebUsersSessionOnce() {
        var request = new MockHttpServletRequest();
        var account = authService.register(new AuthDtos.RegisterRequest("handoff-" + System.nanoTime() + "@example.com", "TestPassword123!", "Web", "test"));
        var started = controller.start(request);
        var claim = new AuthDtos.HandoffClaimRequest(started.code(), started.secret(), "Discord Activity");

        assertThat(controller.claim(request, claim).getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        controller.approve(new TestingAuthenticationToken(account.user().id().toString(), "", "ROLE_USER"),
                new AuthDtos.HandoffApproveRequest(started.code().substring(0, 4).toLowerCase() + "-" + started.code().substring(4)));
        var session = controller.claim(request, claim);
        assertThat(session.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(session.getBody().user().id()).isEqualTo(account.user().id());
        assertThatThrownBy(() -> controller.claim(request, claim)).as("single use").isInstanceOf(ApiException.class);
    }

    @Test
    void wrongSecretAndUnknownCodeAreRejected() {
        var started = controller.start(new MockHttpServletRequest());
        assertThatThrownBy(() -> controller.claim(new MockHttpServletRequest(), new AuthDtos.HandoffClaimRequest(started.code(), "wrong", null)))
                .isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> controller.approve(new TestingAuthenticationToken(UUID.randomUUID().toString(), ""), new AuthDtos.HandoffApproveRequest("ZZZZZZZZ")))
                .isInstanceOf(ApiException.class);
    }

    @Test
    void codesExpire() {
        Instant[] now = { Instant.parse("2026-12-07T00:00:00Z") };
        var service = new LoginHandoffService(new Clock() {
            public java.time.ZoneId getZone() { return ZoneOffset.UTC; }
            public Clock withZone(java.time.ZoneId zone) { return this; }
            public Instant instant() { return now[0]; }
        });
        var started = service.start();
        assertThat(service.claim(started.code(), started.secret())).isNull();
        now[0] = now[0].plus(LoginHandoffService.TTL).plusSeconds(1);
        assertThatThrownBy(() -> service.approve(UUID.randomUUID(), started.code())).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> service.claim(started.code(), started.secret())).isInstanceOf(ApiException.class);
    }
}
