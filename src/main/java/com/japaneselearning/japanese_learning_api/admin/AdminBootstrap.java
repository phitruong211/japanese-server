package com.japaneselearning.japanese_learning_api.admin;

import com.japaneselearning.japanese_learning_api.model.DomainTypes;
import com.japaneselearning.japanese_learning_api.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.Arrays;
import java.util.Locale;

/**
 * Promotes the accounts listed in app.admin-emails to ADMIN at startup. Only accounts that already exist are promoted:
 * registration has no email verification, so promoting on sign-up would hand admin to whoever registers the address first.
 */
@Component
public class AdminBootstrap implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(AdminBootstrap.class);
    private final UserRepository users;
    private final String emails;

    public AdminBootstrap(UserRepository users, @Value("${app.admin-emails:}") String emails) { this.users = users; this.emails = emails; }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        Arrays.stream(emails.split(",")).map(e -> e.trim().toLowerCase(Locale.ROOT)).filter(e -> !e.isEmpty()).distinct().forEach(email ->
                users.findByEmailIgnoreCase(email).ifPresentOrElse(user -> {
                    if (user.getRole() != DomainTypes.Role.ADMIN) {
                        user.setRole(DomainTypes.Role.ADMIN);
                        log.info("Promoted {} to ADMIN from app.admin-emails", email);
                    }
                }, () -> log.warn("app.admin-emails lists {} but no account has that email; register it, then restart", email)));
    }
}
