package com.japaneselearning.japanese_learning_api.discord;

import com.japaneselearning.japanese_learning_api.learning.LearningDtos.Snapshot;
import com.japaneselearning.japanese_learning_api.learning.LearningDtos.SrsCard;
import com.japaneselearning.japanese_learning_api.learning.LearningState;
import com.japaneselearning.japanese_learning_api.model.UserSettings;
import com.japaneselearning.japanese_learning_api.repository.AnkiCardProgressRepository;
import com.japaneselearning.japanese_learning_api.repository.UserSettingsRepository;
import jakarta.persistence.EntityManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Posts the daily study call to a Discord channel and tags linked users who skipped new words or reviews. */
@Component
public class DiscordReminder {
    private static final Logger log = LoggerFactory.getLogger(DiscordReminder.class);
    private final UserSettingsRepository settings;
    private final AnkiCardProgressRepository anki;
    private final EntityManager em;
    private final ObjectMapper json;
    private final HttpClient http = HttpClient.newHttpClient();
    private final String webhookUrl;
    private final String appUrl;
    private final int target;
    private final ZoneId zone;

    public DiscordReminder(UserSettingsRepository settings, AnkiCardProgressRepository anki, EntityManager em, ObjectMapper json,
                           @Value("${app.discord.webhook-url:}") String webhookUrl,
                           @Value("${app.discord.app-url:}") String appUrl,
                           @Value("${app.discord.daily-new-target:30}") int target,
                           @Value("${app.discord.zone:Asia/Ho_Chi_Minh}") String zone) {
        this.settings = settings; this.anki = anki; this.em = em; this.json = json;
        this.webhookUrl = webhookUrl; this.appUrl = appUrl; this.target = target; this.zone = ZoneId.of(zone);
    }

    public record Status(String discordUserId, long newToday, long due) {}

    @Scheduled(cron = "${app.discord.morning-cron:0 0 7 * * *}", zone = "${app.discord.zone:Asia/Ho_Chi_Minh}")
    public void morning() {
        post("☀️ **Chào buổi sáng!** Hôm nay chọn bộ thẻ, học **" + target + " từ mới** và ôn hết thẻ đến hạn nhé.\n" + appUrl
                + "\n21h bot sẽ điểm danh, ai chưa xong sẽ bị gọi tên 👀");
    }

    @Scheduled(cron = "${app.discord.check-cron:0 0 21 * * *}", zone = "${app.discord.zone:Asia/Ho_Chi_Minh}")
    @Transactional(readOnly = true)
    public void check() {
        if (!webhookUrl.isBlank()) post(callout(statuses(Instant.now()), target, appUrl));
    }

    /** Same rules as the web app: a card is new today when its first review falls on today; due when not NEW and due now. */
    List<Status> statuses(Instant now) {
        Instant dayStart = LocalDate.ofInstant(now, zone).atStartOfDay(zone).toInstant();
        List<Status> result = new ArrayList<>();
        for (UserSettings s : settings.findAllByDiscordUserIdIsNotNull()) {
            long newToday = anki.countNewStartedToday(s.getUserId(), null, dayStart);
            long due = anki.countDue(s.getUserId(), now);
            LearningState state = em.find(LearningState.class, s.getUserId());
            if (state != null) for (SrsCard c : json.readValue(state.getPayload(), Snapshot.class).srsCards()) {
                if ("new".equals(c.state())) continue;
                String first = c.firstReviewedAt() != null ? c.firstReviewedAt() : c.lastReviewedAt();
                if (first != null && !Instant.parse(first).isBefore(dayStart)) newToday++;
                if (!Instant.parse(c.dueDate()).isAfter(now)) due++;
            }
            result.add(new Status(s.getDiscordUserId(), newToday, due));
        }
        return result;
    }

    // shortcut: one message caps at 2000 chars (~30 tagged people), split into several posts if the server grows past that.
    static String callout(List<Status> all, int target, String appUrl) {
        if (all.isEmpty()) return null;
        List<String> lines = new ArrayList<>();
        for (Status s : all) {
            List<String> missing = new ArrayList<>();
            if (s.newToday() < target) missing.add("mới học " + s.newToday() + "/" + target + " từ mới");
            if (s.due() > 0) missing.add("còn " + s.due() + " thẻ chưa ôn");
            if (!missing.isEmpty()) lines.add("• <@" + s.discordUserId() + "> " + String.join(", ", missing));
        }
        if (lines.isEmpty()) return "🎉 **Điểm danh 21h:** cả nhóm đã học đủ " + target + " từ mới và ôn hết thẻ. Giỏi lắm!";
        return "⏰ **Điểm danh 21h** — chưa xong bài hôm nay:\n" + String.join("\n", lines) + "\nVào học ngay: " + appUrl;
    }

    private void post(String content) {
        if (webhookUrl.isBlank() || content == null) return;
        String body = json.writeValueAsString(Map.of("content", content, "allowed_mentions", Map.of("parse", List.of("users"))));
        try {
            HttpResponse<Void> res = http.send(HttpRequest.newBuilder(URI.create(webhookUrl))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.discarding());
            if (res.statusCode() >= 300) log.warn("Discord webhook trả về {}", res.statusCode());
        } catch (IOException e) {
            log.warn("Không gửi được tin Discord", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
