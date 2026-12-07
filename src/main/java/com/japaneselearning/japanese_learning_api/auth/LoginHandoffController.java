package com.japaneselearning.japanese_learning_api.auth;

import com.japaneselearning.japanese_learning_api.common.RateLimiter;
import com.japaneselearning.japanese_learning_api.security.CurrentUser;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.time.Duration;
import java.util.UUID;

@RestController
public class LoginHandoffController {
    private final LoginHandoffService handoffs;
    private final AuthService authService;
    private final RateLimiter limiter;

    public LoginHandoffController(LoginHandoffService handoffs, AuthService authService, RateLimiter limiter) {
        this.handoffs = handoffs; this.authService = authService; this.limiter = limiter;
    }

    @PostMapping("/api/v1/auth/handoff")
    LoginHandoffService.Started start(HttpServletRequest request) {
        limiter.check("handoff-start", limiter.client(request), 10, Duration.ofMinutes(1), "Bạn thử quá nhiều lần. Hãy đợi một lát.");
        return handoffs.start();
    }

    /** 202 while the code waits for approval; 200 with a session once approved. */
    @PostMapping("/api/v1/auth/handoff/claim")
    ResponseEntity<AuthDtos.AuthResponse> claim(HttpServletRequest request, @Valid @RequestBody AuthDtos.HandoffClaimRequest body) {
        limiter.check("handoff-claim", limiter.client(request), 120, Duration.ofMinutes(1), "Bạn thử quá nhiều lần. Hãy đợi một lát.");
        UUID userId = handoffs.claim(body.code(), body.secret());
        return userId == null ? ResponseEntity.status(HttpStatus.ACCEPTED).build() : ResponseEntity.ok(authService.issueFor(userId, body.deviceName()));
    }

    /** Outside /auth/** so it requires the signed-in web user. */
    @PostMapping("/api/v1/users/me/handoff") @ResponseStatus(HttpStatus.NO_CONTENT)
    void approve(Authentication authentication, @Valid @RequestBody AuthDtos.HandoffApproveRequest body) {
        handoffs.approve(CurrentUser.id(authentication), body.code());
    }
}
