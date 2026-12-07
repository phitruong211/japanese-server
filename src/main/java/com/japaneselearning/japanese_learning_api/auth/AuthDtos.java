package com.japaneselearning.japanese_learning_api.auth;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.UUID;

public final class AuthDtos {
    private AuthDtos() {}

    public record RegisterRequest(
            @NotBlank @Email @Size(max = 320) String email,
            @NotBlank @Size(min = 8, max = 72) String password,
            @NotBlank @Size(max = 100) String displayName,
            @Size(max = 200) String deviceName) {}

    public record LoginRequest(
            @NotBlank @Email String email,
            @NotBlank String password,
            @Size(max = 200) String deviceName) {}

    public record GoogleLoginRequest(@NotBlank String idToken, @Size(max = 200) String deviceName) {}
    public record GoogleLinkRequest(@NotBlank String idToken) {}
    /** create=false only signs in a linked account; create=true also makes a new account for an unlinked Discord user. */
    public record DiscordLoginRequest(@NotBlank @Size(max = 200) String code, boolean create, @Size(max = 200) String deviceName) {}
    public record DiscordLinkRequest(@NotBlank @Size(max = 200) String code) {}
    public record HandoffClaimRequest(@NotBlank @Size(max = 20) String code, @NotBlank @Size(max = 100) String secret, @Size(max = 200) String deviceName) {}
    public record HandoffApproveRequest(@NotBlank @Size(max = 20) String code) {}
    public record RefreshRequest(@NotBlank String refreshToken, @Size(max = 200) String deviceName) {}
    public record LogoutRequest(@NotBlank String refreshToken) {}
    public record AuthResponse(String accessToken, String refreshToken, long expiresIn, UserResponse user) {}
    public record UserResponse(UUID id, String email, String displayName, String avatarUrl, String role,
                               String locale, String timezone, Instant createdAt, boolean googleLinked,
                               boolean discordLinked) {}
}
