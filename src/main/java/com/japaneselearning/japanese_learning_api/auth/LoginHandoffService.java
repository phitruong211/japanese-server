package com.japaneselearning.japanese_learning_api.auth;

import com.japaneselearning.japanese_learning_api.common.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Sign in on another screen: the Discord Activity cannot open Google's popup, so it shows a short code, the user signs in
 * on the normal web (any method) and approves that code, and the Activity claims the session with its secret.
 */
// shortcut: codes live in this instance's memory and vanish on restart; move to the database before running several backend instances.
@Service
public class LoginHandoffService {
    public record Started(String code, String secret, long expiresIn) {}
    private record Handoff(byte[] secretHash, Instant expiresAt, UUID userId) {}

    static final Duration TTL = Duration.ofMinutes(10);
    private static final String ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"; // no 0/O, 1/I/L
    private final ConcurrentHashMap<String, Handoff> handoffs = new ConcurrentHashMap<>();
    private final SecureRandom random = new SecureRandom();
    private final Clock clock;

    public LoginHandoffService() { this(Clock.systemUTC()); }
    LoginHandoffService(Clock clock) { this.clock = clock; }

    public Started start() {
        Instant now = clock.instant();
        handoffs.values().removeIf(h -> h.expiresAt().isBefore(now));
        if (handoffs.size() > 10_000) throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "Máy chủ đang bận. Hãy thử lại sau ít phút.");
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String secret = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        String code;
        do { code = randomCode(); } while (handoffs.putIfAbsent(code, new Handoff(hash(secret), now.plus(TTL), null)) != null);
        return new Started(code, secret, TTL.toSeconds());
    }

    /** The signed-in web user hands their account to the screen showing this code. */
    public void approve(UUID userId, String code) {
        String key = normalize(code);
        if (handoffs.computeIfPresent(key, (k, h) -> live(h) ? new Handoff(h.secretHash(), h.expiresAt(), userId) : null) == null)
            throw ApiException.notFound("Mã không đúng hoặc đã hết hạn. Hãy lấy mã mới trong Discord.");
    }

    /** The approved user's id once, or null while still waiting. */
    public UUID claim(String code, String secret) {
        String key = normalize(code);
        Handoff handoff = handoffs.get(key);
        if (handoff == null || !live(handoff) || !MessageDigest.isEqual(handoff.secretHash(), hash(secret)))
            throw ApiException.notFound("Mã đăng nhập đã hết hạn. Hãy thử lại.");
        if (handoff.userId() == null) return null;
        return handoffs.remove(key, handoff) ? handoff.userId() : null;
    }

    private boolean live(Handoff handoff) { return handoff.expiresAt().isAfter(clock.instant()); }

    private String randomCode() {
        StringBuilder code = new StringBuilder(8);
        for (int i = 0; i < 8; i++) code.append(ALPHABET.charAt(random.nextInt(ALPHABET.length())));
        return code.toString();
    }

    static String normalize(String code) { return code == null ? "" : code.replaceAll("[\\s-]", "").toUpperCase(java.util.Locale.ROOT); }

    private static byte[] hash(String value) {
        try { return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)); }
        catch (Exception ex) { throw new IllegalStateException(ex); }
    }
}
