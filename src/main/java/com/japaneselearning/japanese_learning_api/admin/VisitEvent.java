package com.japaneselearning.japanese_learning_api.admin;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

/** One page-section view. Guests have only a browser-generated visitorId; signed-in visits also carry the user id. */
@Entity @Table(name = "visit_events")
@Getter @Setter
public class VisitEvent {
    @Id private UUID id;
    @Column(name = "visitor_id", nullable = false, length = 36) private String visitorId;
    @Column(name = "user_id") private UUID userId;
    @Column(nullable = false, length = 61) private String section;
    @Column(name = "occurred_at", nullable = false) private Instant occurredAt;
}
