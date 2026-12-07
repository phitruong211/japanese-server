package com.japaneselearning.japanese_learning_api.auth;

import com.japaneselearning.japanese_learning_api.common.ApiException;
import com.japaneselearning.japanese_learning_api.model.RefreshToken;
import com.japaneselearning.japanese_learning_api.model.User;
import com.japaneselearning.japanese_learning_api.model.UserSettings;
import com.japaneselearning.japanese_learning_api.repository.RefreshTokenRepository;
import com.japaneselearning.japanese_learning_api.repository.UserRepository;
import com.japaneselearning.japanese_learning_api.repository.UserSettingsRepository;
import com.japaneselearning.japanese_learning_api.security.JwtService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Locale;
import java.util.UUID;

@Service
public class AuthService {
    private final UserRepository users;
    private final UserSettingsRepository settings;
    private final RefreshTokenRepository refreshTokens;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final GoogleTokenVerifier googleVerifier;
    private final DiscordOAuthClient discordClient;
    private final long refreshTokenDays;
    private final SecureRandom secureRandom = new SecureRandom();

    public AuthService(UserRepository users, UserSettingsRepository settings, RefreshTokenRepository refreshTokens,
                       PasswordEncoder passwordEncoder, JwtService jwtService, GoogleTokenVerifier googleVerifier, DiscordOAuthClient discordClient,
                       @Value("${app.jwt.refresh-token-days}") long refreshTokenDays) {
        this.users = users;
        this.settings = settings;
        this.refreshTokens = refreshTokens;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
        this.googleVerifier = googleVerifier;
        this.discordClient = discordClient;
        this.refreshTokenDays = refreshTokenDays;
    }

    @Transactional
    public AuthDtos.AuthResponse register(AuthDtos.RegisterRequest request) {
        String email = normalizeEmail(request.email());
        if (users.existsByEmailIgnoreCase(email)) throw ApiException.conflict("Email đã được sử dụng");
        User user = new User();
        user.setId(UUID.randomUUID());
        user.setEmail(email);
        user.setPasswordHash(passwordEncoder.encode(request.password()));
        user.setDisplayName(request.displayName().trim());
        create(user);
        return issue(user, request.deviceName());
    }

    private void create(User user) {
        // Flush the parent first. UserSettings uses @MapsId, so Hibernate must
        // know that the User is persistent before it inserts the settings row.
        users.saveAndFlush(user);
        UserSettings preferences = new UserSettings();
        preferences.setUser(user);
        settings.saveAndFlush(preferences);
    }

    @Transactional
    public AuthDtos.AuthResponse loginWithGoogle(AuthDtos.GoogleLoginRequest request) {
        GoogleTokenVerifier.GoogleIdentity google = googleVerifier.verify(request.idToken());
        User user = users.findByGoogleSub(google.subject()).orElse(null);
        if (user == null) {
            String email = normalizeEmail(google.email());
            // Never merge into an existing password account by email alone: it may have been registered by someone else.
            if (users.existsByEmailIgnoreCase(email)) throw new ApiException(HttpStatus.CONFLICT, "GOOGLE_NOT_LINKED",
                    "Email này đã có tài khoản. Hãy đăng nhập bằng mật khẩu rồi liên kết Google trong Cài đặt → Tài khoản.");
            user = new User();
            user.setId(UUID.randomUUID());
            user.setEmail(email);
            user.setGoogleSub(google.subject());
            user.setDisplayName(google.displayName());
            user.setAvatarUrl(google.pictureUrl());
            user.setEmailVerifiedAt(Instant.now());
            create(user);
        }
        requireActive(user);
        user.setLastLoginAt(Instant.now());
        return issue(user, request.deviceName());
    }

    @Transactional
    public AuthDtos.UserResponse linkGoogle(UUID userId, String idToken) {
        GoogleTokenVerifier.GoogleIdentity google = googleVerifier.verify(idToken);
        User user = users.findById(userId).orElseThrow(() -> ApiException.notFound("Không tìm thấy người dùng"));
        requireActive(user);
        users.findByGoogleSub(google.subject()).filter(owner -> !owner.getId().equals(userId)).ifPresent(owner -> {
            throw new ApiException(HttpStatus.CONFLICT, "GOOGLE_ALREADY_LINKED", "Tài khoản Google này đã liên kết với tài khoản khác.");
        });
        user.setGoogleSub(google.subject());
        if (user.getAvatarUrl() == null) user.setAvatarUrl(google.pictureUrl());
        return toResponse(user);
    }

    @Transactional
    public AuthDtos.AuthResponse loginWithDiscord(AuthDtos.DiscordLoginRequest request) {
        DiscordOAuthClient.DiscordIdentity discord = discordClient.exchange(request.code());
        User user = users.findByDiscordId(discord.id()).orElse(null);
        if (user == null) {
            if (!request.create()) throw new ApiException(HttpStatus.CONFLICT, "DISCORD_NOT_LINKED",
                    "Tài khoản Discord này chưa liên kết với tài khoản học nào.");
            user = new User();
            user.setId(UUID.randomUUID());
            // Discord accounts sign in through Discord only; a reserved .invalid address keeps the email column unique and unreachable.
            user.setEmail(discord.id() + "@discord.invalid");
            user.setDiscordId(discord.id());
            user.setDisplayName(discord.displayName());
            create(user);
        }
        requireActive(user);
        remindOnDiscord(user.getId(), discord.id(), false);
        user.setLastLoginAt(Instant.now());
        return issue(user, request.deviceName());
    }

    @Transactional
    public AuthDtos.UserResponse linkDiscord(UUID userId, String code) {
        DiscordOAuthClient.DiscordIdentity discord = discordClient.exchange(code);
        User user = users.findById(userId).orElseThrow(() -> ApiException.notFound("Không tìm thấy người dùng"));
        requireActive(user);
        users.findByDiscordId(discord.id()).filter(owner -> !owner.getId().equals(userId)).ifPresent(owner -> {
            throw new ApiException(HttpStatus.CONFLICT, "DISCORD_ALREADY_LINKED", "Tài khoản Discord này đã liên kết với tài khoản khác.");
        });
        user.setDiscordId(discord.id());
        remindOnDiscord(userId, discord.id(), true);
        return toResponse(user);
    }

    /** The 21h study check tags this ID; a verified link replaces a hand-typed one. */
    private void remindOnDiscord(UUID userId, String discordId, boolean replace) {
        settings.findById(userId).filter(s -> replace || s.getDiscordUserId() == null).ifPresent(s -> s.setDiscordUserId(discordId));
    }

    /** A new session for an account that proved itself elsewhere (see LoginHandoffService). */
    @Transactional
    public AuthDtos.AuthResponse issueFor(UUID userId, String deviceName) {
        User user = users.findById(userId).orElseThrow(() -> ApiException.notFound("Không tìm thấy người dùng"));
        requireActive(user);
        user.setLastLoginAt(Instant.now());
        return issue(user, deviceName);
    }

    @Transactional
    public AuthDtos.AuthResponse login(AuthDtos.LoginRequest request) {
        User user = users.findByEmailIgnoreCase(normalizeEmail(request.email()))
                .orElseThrow(() -> ApiException.unauthorized("Email hoặc mật khẩu không đúng"));
        if (!passwordEncoder.matches(request.password(), user.getPasswordHash())
                || user.getStatus() != com.japaneselearning.japanese_learning_api.model.DomainTypes.UserStatus.ACTIVE) {
            throw ApiException.unauthorized("Email hoặc mật khẩu không đúng");
        }
        user.setLastLoginAt(Instant.now());
        return issue(user, request.deviceName());
    }

    @Transactional
    public AuthDtos.AuthResponse refresh(AuthDtos.RefreshRequest request) {
        RefreshToken stored = refreshTokens.findByTokenHash(hash(request.refreshToken()))
                .orElseThrow(() -> ApiException.unauthorized("Refresh token không hợp lệ"));
        if (stored.getRevokedAt() != null || stored.getExpiresAt().isBefore(Instant.now())) {
            throw ApiException.unauthorized("Refresh token đã hết hạn hoặc bị thu hồi");
        }
        // A locked or disabled account must not be able to renew its session.
        requireActive(stored.getUser());
        if (refreshTokens.revokeIfActive(stored.getId(), Instant.now()) == 0) {
            throw ApiException.unauthorized("Refresh token đã hết hạn hoặc bị thu hồi");
        }
        return issue(stored.getUser(), request.deviceName());
    }

    @Transactional
    public void logout(String rawToken) {
        refreshTokens.findByTokenHash(hash(rawToken)).ifPresent(token -> token.setRevokedAt(Instant.now()));
    }

    @Transactional(readOnly = true)
    public AuthDtos.UserResponse me(UUID userId) {
        User user = users.findById(userId).orElseThrow(() -> ApiException.notFound("Không tìm thấy người dùng"));
        requireActive(user);
        return toResponse(user);
    }

    private void requireActive(User user) {
        if (user.getStatus() != com.japaneselearning.japanese_learning_api.model.DomainTypes.UserStatus.ACTIVE) {
            throw ApiException.unauthorized("Tài khoản không còn hoạt động");
        }
    }

    private AuthDtos.AuthResponse issue(User user, String deviceName) {
        byte[] bytes = new byte[32];
        secureRandom.nextBytes(bytes);
        String rawRefreshToken = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        RefreshToken refreshToken = new RefreshToken();
        refreshToken.setId(UUID.randomUUID());
        refreshToken.setUser(user);
        refreshToken.setTokenHash(hash(rawRefreshToken));
        refreshToken.setDeviceName(deviceName == null ? null : deviceName.trim());
        refreshToken.setCreatedAt(Instant.now());
        refreshToken.setExpiresAt(Instant.now().plus(refreshTokenDays, ChronoUnit.DAYS));
        refreshTokens.save(refreshToken);
        return new AuthDtos.AuthResponse(jwtService.createAccessToken(user), rawRefreshToken,
                jwtService.accessTokenSeconds(), toResponse(user));
    }

    private String hash(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private String normalizeEmail(String email) { return email.trim().toLowerCase(Locale.ROOT); }

    private AuthDtos.UserResponse toResponse(User user) {
        return new AuthDtos.UserResponse(user.getId(), user.getEmail(), user.getDisplayName(), user.getAvatarUrl(),
                user.getRole().name(), user.getLocale(), user.getTimezone(), user.getCreatedAt(), user.getGoogleSub() != null,
                user.getDiscordId() != null);
    }
}
