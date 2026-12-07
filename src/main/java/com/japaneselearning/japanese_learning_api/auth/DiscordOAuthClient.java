package com.japaneselearning.japanese_learning_api.auth;

import com.japaneselearning.japanese_learning_api.common.ApiException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;

/** Exchanges the OAuth code from the Discord Embedded App SDK (authorize command) for the user's verified Discord identity. */
@Component
public class DiscordOAuthClient {
    public record DiscordIdentity(String id, String displayName) {}

    private static final String API = "https://discord.com/api/v10";
    private final String clientId;
    private final String clientSecret;
    private final ObjectMapper json;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    public DiscordOAuthClient(@Value("${app.discord.client-id:}") String clientId,
                              @Value("${app.discord.client-secret:}") String clientSecret, ObjectMapper json) {
        this.clientId = clientId.trim();
        this.clientSecret = clientSecret.trim();
        this.json = json;
    }

    public DiscordIdentity exchange(String code) {
        if (clientId.isEmpty() || clientSecret.isEmpty())
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "DISCORD_DISABLED", "Đăng nhập Discord chưa được cấu hình trên máy chủ.");
        String form = "client_id=" + enc(clientId) + "&client_secret=" + enc(clientSecret)
                + "&grant_type=authorization_code&code=" + enc(code);
        Map<?, ?> token = send(HttpRequest.newBuilder(URI.create(API + "/oauth2/token"))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form)));
        if (!(token.get("access_token") instanceof String accessToken))
            throw ApiException.unauthorized("Phiên đăng nhập Discord không hợp lệ hoặc đã hết hạn. Hãy thử lại.");
        Map<?, ?> me = send(HttpRequest.newBuilder(URI.create(API + "/users/@me")).header("Authorization", "Bearer " + accessToken).GET());
        if (!(me.get("id") instanceof String id) || !id.matches("\\d{17,20}"))
            throw ApiException.unauthorized("Discord không trả về danh tính hợp lệ.");
        String name = me.get("global_name") instanceof String global && !global.isBlank() ? global
                : me.get("username") instanceof String username ? username : "Discord " + id;
        return new DiscordIdentity(id, name.length() > 100 ? name.substring(0, 100) : name);
    }

    private Map<?, ?> send(HttpRequest.Builder request) {
        HttpResponse<String> response;
        try {
            response = http.send(request.timeout(Duration.ofSeconds(15)).build(), HttpResponse.BodyHandlers.ofString());
        } catch (IOException ex) {
            throw new ApiException(HttpStatus.BAD_GATEWAY, "DISCORD_UNAVAILABLE", "Không kết nối được Discord. Hãy thử lại.");
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new ApiException(HttpStatus.BAD_GATEWAY, "DISCORD_UNAVAILABLE", "Không kết nối được Discord. Hãy thử lại.");
        }
        if (response.statusCode() == 400 || response.statusCode() == 401)
            throw ApiException.unauthorized("Phiên đăng nhập Discord không hợp lệ hoặc đã hết hạn. Hãy thử lại.");
        if (response.statusCode() >= 300)
            throw new ApiException(HttpStatus.BAD_GATEWAY, "DISCORD_UNAVAILABLE", "Discord đang lỗi (" + response.statusCode() + "). Hãy thử lại.");
        return json.readValue(response.body(), Map.class);
    }

    private static String enc(String value) { return URLEncoder.encode(value, StandardCharsets.UTF_8); }
}
