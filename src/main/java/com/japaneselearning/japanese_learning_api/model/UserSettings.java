package com.japaneselearning.japanese_learning_api.model;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.Instant;
import java.math.BigDecimal;
import java.util.UUID;

@Entity
@Table(name = "user_settings")
@Getter @Setter @NoArgsConstructor
public class UserSettings {
    @Id @Column(name = "user_id") private UUID userId;
    @MapsId @OneToOne(fetch = FetchType.LAZY) @JoinColumn(name = "user_id") private User user;
    @Column(nullable = false, length = 30) private String theme = "light";
    @Column(name = "font_size", nullable = false, length = 20) private String fontSize = "medium";
    @Column(name = "show_furigana", nullable = false) private boolean showFurigana = true;
    @Column(name = "show_furigana_front", nullable = false) private boolean showFuriganaFront = true;
    @Column(name = "show_furigana_back", nullable = false) private boolean showFuriganaBack = true;
    @Column(name = "auto_play_audio", nullable = false) private boolean autoPlayAudio;
    @Column(name = "daily_goal", nullable = false) private int dailyGoal = 20;
    @Column(name = "anki_session_minutes", nullable = false) private int ankiSessionMinutes;
    @Column(name = "srs_daily_new_limit", nullable = false) private int srsDailyNewLimit = 20;
    @Column(name = "srs_again_minutes", nullable = false) private int srsAgainMinutes = 1;
    @Column(name = "srs_good_minutes", nullable = false) private int srsGoodMinutes = 10;
    @Column(name = "srs_desired_retention", nullable = false, precision = 4, scale = 3)
    private BigDecimal srsDesiredRetention = new BigDecimal("0.900");
    @Column(name = "discord_user_id", length = 20) private String discordUserId;
    @Column(name = "reduced_motion", nullable = false) private boolean reducedMotion;
    @UpdateTimestamp @Column(name = "updated_at", nullable = false) private Instant updatedAt;
}
