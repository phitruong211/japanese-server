package com.japaneselearning.japanese_learning_api.admin;

import com.japaneselearning.japanese_learning_api.common.RateLimiter;
import com.japaneselearning.japanese_learning_api.security.CurrentUser;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.time.Duration;
import java.util.UUID;

/** Admin dashboard (users, study habits, decks) and the anonymous visit beacon that feeds it. /admin/** also requires ROLE_ADMIN in SecurityConfig. */
@RestController
@RequestMapping("/api/v1")
public class AdminController {
    public record VisitRequest(String visitorId, String section) {}
    private final AdminService admin;
    private final RateLimiter limiter;

    public AdminController(AdminService admin, RateLimiter limiter) { this.admin = admin; this.limiter = limiter; }

    @PostMapping("/events/visit")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void visit(Authentication auth, @RequestBody VisitRequest body, HttpServletRequest request) {
        limiter.check("visit", limiter.client(request), 60, Duration.ofMinutes(1), "Quá nhiều yêu cầu");
        UUID userId = auth == null || auth instanceof AnonymousAuthenticationToken ? null : CurrentUser.id(auth);
        admin.recordVisit(body.visitorId(), userId, body.section());
    }

    @GetMapping("/admin/overview")
    AdminService.Overview overview(Authentication auth, @RequestParam(required = false) Integer days) {
        return admin.overview(CurrentUser.id(auth), days);
    }

    @GetMapping("/admin/users")
    AdminService.UserPage users(Authentication auth, @RequestParam(required = false) String query, @RequestParam(required = false) String sort,
                                @RequestParam(defaultValue = "0") int page) {
        return admin.users(CurrentUser.id(auth), query, sort, page);
    }

    @GetMapping("/admin/users/{id}")
    AdminService.UserDetail user(Authentication auth, @PathVariable UUID id) { return admin.user(CurrentUser.id(auth), id); }

    @PatchMapping("/admin/users/{id}")
    AdminService.UserRow updateUser(Authentication auth, @PathVariable UUID id, @RequestBody AdminService.UpdateUser body) {
        return admin.updateUser(CurrentUser.id(auth), id, body);
    }

    @GetMapping("/admin/decks")
    AdminService.DeckPage decks(Authentication auth, @RequestParam(required = false) String query, @RequestParam(required = false) String filter,
                                @RequestParam(required = false) String sort, @RequestParam(defaultValue = "0") int page) {
        return admin.decks(CurrentUser.id(auth), query, filter, sort, page);
    }

    @PostMapping("/admin/decks/{id}/unlist")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void unlist(Authentication auth, @PathVariable UUID id) { admin.unlist(CurrentUser.id(auth), id); }

    @DeleteMapping("/admin/decks/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(Authentication auth, @PathVariable UUID id) { admin.delete(CurrentUser.id(auth), id); }
}
