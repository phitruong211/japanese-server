package com.japaneselearning.japanese_learning_api.admin;

import com.japaneselearning.japanese_learning_api.common.ApiException;
import com.japaneselearning.japanese_learning_api.deck.DeckReport;
import com.japaneselearning.japanese_learning_api.model.Deck;
import com.japaneselearning.japanese_learning_api.model.DomainTypes;
import com.japaneselearning.japanese_learning_api.model.User;
import com.japaneselearning.japanese_learning_api.repository.UserRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.PersistenceContext;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Read-mostly admin views: who uses the app (accounts and anonymous guests), how they study, and every deck.
 * Every method re-checks the caller's role in the database because the JWT role claim lives for up to 15 minutes.
 */
@Service
public class AdminService {
    /** shortcut: all day/hour buckets use UTC+7 (the app's default timezone, no DST); switch to per-user zones if users spread across regions. */
    static final ZoneOffset ZONE = ZoneOffset.ofHours(7);
    private static final int PAGE_SIZE = 30;
    private static final String REVIEWS = """
        (select user_id, reviewed_at, rating from anki_review_logs where reviewed_at >= ?1 and undone_at is null
         union all select user_id, reviewed_at, rating from builtin_review_logs where reviewed_at >= ?1 and undone_at is null) r""";
    private static final String LOCAL = "timestampadd(hour, 7, %s)";

    public record Totals(long users, long newUsers, long lockedUsers, long activeLearners, long guestVisitors, long memberVisitors,
                         long views, long reviews, Double retention, long decks, long publicDecks, long underReview, long removedDecks, long openReports) {}
    public record Day(LocalDate date, long views, long guests, long members, long reviews, long correct, long learners, long newUsers) {}
    public record Count(String key, long count) {}
    public record Overview(int days, Totals totals, List<Day> daily, long[] hours, long[] weekdays, List<Count> sections, List<UserRow> topLearners) {}
    public record UserRow(UUID id, String email, String displayName, String role, String status, boolean google, Instant createdAt,
                          Instant lastLoginAt, Instant lastSeenAt, Instant lastReviewAt, long decks, long reviews30, Double retention30) {}
    public record UserPage(List<UserRow> users, int page, int totalPages, long total) {}
    public record DeckRow(UUID id, String name, UUID ownerId, String owner, String ownerEmail, String sourceType, String visibility,
                          String moderation, int cardCount, int downloads, String level, String shareToken, Instant createdAt,
                          Instant updatedAt, Instant publishedAt, String removedReason, long openReports) {}
    public record DeckPage(List<DeckRow> decks, int page, int totalPages, long total) {}
    public record UserDetail(UserRow user, long totalReviews, int activeDays30, int streak, Double avgAnswerSeconds, long visits30,
                             List<Day> daily, long[] hours, long[] weekdays, List<Count> sections, List<DeckRow> decks) {}
    public record UpdateUser(String role, String status) {}

    private final UserRepository users;
    @PersistenceContext private EntityManager em;

    public AdminService(UserRepository users) { this.users = users; }

    void requireAdmin(UUID adminId) {
        var user = users.findById(adminId).orElseThrow(() -> ApiException.unauthorized("Bạn cần đăng nhập"));
        if (user.getRole() != DomainTypes.Role.ADMIN || user.getStatus() != DomainTypes.UserStatus.ACTIVE)
            throw new ApiException(HttpStatus.FORBIDDEN, "Chỉ quản trị viên được thực hiện thao tác này");
    }

    private static ApiException bad(String message) { return new ApiException(HttpStatus.BAD_REQUEST, message); }
    private static long num(Object value) { return value == null ? 0 : ((Number) value).longValue(); }
    private static LocalDate date(Object value) {
        return value instanceof java.sql.Date d ? d.toLocalDate() : value instanceof LocalDate d ? d : LocalDate.parse(value.toString().substring(0, 10));
    }
    private static LocalDate today() { return LocalDate.now(ZONE); }
    /** Start of the first local day in a window of `days` days ending today. */
    private static Instant since(int days) { return today().minusDays(days - 1L).atStartOfDay(ZONE).toInstant(); }
    private static int days(Integer days) {
        int value = days == null ? 30 : days;
        if (value < 1 || value > 365) throw bad("Khoảng ngày phải từ 1 đến 365");
        return value;
    }
    private static Double ratio(long part, long whole) { return whole == 0 ? null : (double) part / whole; }

    @SuppressWarnings("unchecked")
    private List<Object[]> rows(String sql, Instant from) {
        return em.createNativeQuery(sql).setParameter(1, from).getResultList();
    }

    // ---------- overview ----------
    @Transactional(readOnly = true)
    public Overview overview(UUID adminId, Integer requestedDays) {
        requireAdmin(adminId);
        int days = days(requestedDays);
        Instant from = since(days);
        String reviewDay = "cast(" + LOCAL.formatted("reviewed_at") + " as date)";
        String visitDay = "cast(" + LOCAL.formatted("occurred_at") + " as date)";
        String userDay = "cast(" + LOCAL.formatted("created_at") + " as date)";

        Map<LocalDate, long[]> byDay = new TreeMap<>();
        for (int i = 0; i < days; i++) byDay.put(today().minusDays(days - 1L - i), new long[6]);
        for (Object[] r : rows("select " + visitDay + ", count(*), count(distinct case when user_id is null then visitor_id end), count(distinct user_id) from visit_events where occurred_at >= ?1 group by " + visitDay, from)) {
            long[] d = byDay.get(date(r[0])); if (d == null) continue;
            d[0] = num(r[1]); d[1] = num(r[2]); d[2] = num(r[3]);
        }
        for (Object[] r : rows("select " + reviewDay + ", count(*), sum(case when rating <> 'AGAIN' then 1 else 0 end), count(distinct user_id) from " + REVIEWS + " group by " + reviewDay, from)) {
            long[] d = byDay.get(date(r[0])); if (d == null) continue;
            d[3] = num(r[1]); d[4] = num(r[2]); d[5] = num(r[3]);
        }
        Map<LocalDate, Long> newUsers = new HashMap<>();
        for (Object[] r : rows("select " + userDay + ", count(*) from app_users where created_at >= ?1 group by " + userDay, from)) newUsers.put(date(r[0]), num(r[1]));
        List<Day> daily = byDay.entrySet().stream().map(e -> { long[] d = e.getValue();
            return new Day(e.getKey(), d[0], d[1], d[2], d[3], d[4], d[5], newUsers.getOrDefault(e.getKey(), 0L)); }).toList();

        long[] hours = new long[24], weekdays = new long[7];
        for (Object[] r : rows("select hour(" + LOCAL.formatted("reviewed_at") + "), dayofweek(" + LOCAL.formatted("reviewed_at") + "), count(*) from " + REVIEWS
                + " group by hour(" + LOCAL.formatted("reviewed_at") + "), dayofweek(" + LOCAL.formatted("reviewed_at") + ")", from)) {
            hours[(int) num(r[0])] += num(r[2]);
            weekdays[((int) num(r[1]) + 5) % 7] += num(r[2]); // SQL 1 = Sunday; index 0 = Monday
        }

        Object[] visitors = rows("select count(distinct case when user_id is null then visitor_id end), count(distinct user_id), count(*) from visit_events where occurred_at >= ?1", from).getFirst();
        Object[] reviews = rows("select count(*), sum(case when rating <> 'AGAIN' then 1 else 0 end), count(distinct user_id) from " + REVIEWS, from).getFirst();
        var sections = rows("select section, count(*) from visit_events where occurred_at >= ?1 group by section order by count(*) desc", from)
                .stream().limit(12).map(r -> new Count((String) r[0], num(r[1]))).toList();

        Totals totals = new Totals(
                count("select count(u) from User u"),
                em.createQuery("select count(u) from User u where u.createdAt >= :from", Long.class).setParameter("from", from).getSingleResult(),
                count("select count(u) from User u where u.status <> com.japaneselearning.japanese_learning_api.model.DomainTypes.UserStatus.ACTIVE"),
                num(reviews[2]), num(visitors[0]), num(visitors[1]), num(visitors[2]), num(reviews[0]), ratio(num(reviews[1]), num(reviews[0])),
                count("select count(d) from Deck d where d.deletedAt is null"),
                count("select count(d) from Deck d where d.deletedAt is null and d.visibility = com.japaneselearning.japanese_learning_api.model.DomainTypes.Visibility.PUBLIC"),
                count("select count(d) from Deck d where d.deletedAt is null and d.moderationStatus = 'UNDER_REVIEW'"),
                count("select count(d) from Deck d where d.deletedAt is null and d.moderationStatus = 'REMOVED'"),
                em.createQuery("select count(r) from DeckReport r where r.status = :open", Long.class).setParameter("open", DeckReport.OPEN).getSingleResult());

        List<UUID> top = rows("select user_id, count(*) from " + REVIEWS + " group by user_id order by count(*) desc", from).stream().limit(5)
                .map(r -> uuid(r[0])).filter(Objects::nonNull).toList();
        Map<UUID, User> topUsers = users.findAllById(top).stream().collect(Collectors.toMap(User::getId, Function.identity()));
        List<UserRow> topLearners = userRows(top.stream().map(topUsers::get).filter(Objects::nonNull).toList());
        return new Overview(days, totals, daily, hours, weekdays, sections, topLearners);
    }

    private long count(String jpql) { return em.createQuery(jpql, Long.class).getSingleResult(); }

    /** Native queries return binary(16) on MySQL and UUID on H2. */
    private static UUID uuid(Object value) {
        if (value instanceof UUID id) return id;
        if (value instanceof byte[] bytes && bytes.length == 16) {
            var buffer = java.nio.ByteBuffer.wrap(bytes);
            return new UUID(buffer.getLong(), buffer.getLong());
        }
        return value == null ? null : UUID.fromString(value.toString());
    }

    // ---------- users ----------
    @Transactional(readOnly = true)
    public UserPage users(UUID adminId, String query, String sort, int page) {
        requireAdmin(adminId);
        if (page < 0) throw bad("Trang không hợp lệ");
        String text = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        if (text.length() > 100) throw bad("Từ khóa tối đa 100 ký tự");
        String pattern = "%" + text.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
        String where = " from User u where lower(u.email) like :p escape '!' or lower(u.displayName) like :p escape '!'";
        String order = switch (sort == null ? "recent" : sort) {
            case "login" -> " order by u.lastLoginAt desc nulls last, u.id";
            case "name" -> " order by lower(u.displayName), u.id";
            default -> " order by u.createdAt desc, u.id";
        };
        long total = em.createQuery("select count(u)" + where, Long.class).setParameter("p", pattern).getSingleResult();
        var found = em.createQuery("select u" + where + order, User.class).setParameter("p", pattern)
                .setFirstResult(page * PAGE_SIZE).setMaxResults(PAGE_SIZE).getResultList();
        return new UserPage(userRows(found), page, (int) ((total + PAGE_SIZE - 1) / PAGE_SIZE), total);
    }

    /** Batches the per-user numbers for one page of users: a fixed number of grouped queries, not one per user. */
    private List<UserRow> userRows(List<User> list) {
        if (list.isEmpty()) return List.of();
        var ids = list.stream().map(User::getId).toList();
        Instant from = since(30);
        Map<UUID, long[]> reviews = new HashMap<>();
        Map<UUID, Instant> lastReview = new HashMap<>();
        for (Object[] r : em.createQuery("""
                select r.user.id, count(r), sum(case when r.rating <> com.japaneselearning.japanese_learning_api.model.DomainTypes.AnkiRating.AGAIN then 1 else 0 end)
                from AnkiReviewLog r where r.user.id in :ids and r.reviewedAt >= :from and r.undoneAt is null group by r.user.id""", Object[].class)
                .setParameter("ids", ids).setParameter("from", from).getResultList())
            reviews.merge((UUID) r[0], new long[]{num(r[1]), num(r[2])}, (a, b) -> new long[]{a[0] + b[0], a[1] + b[1]});
        for (Object[] r : em.createQuery("""
                select b.userId, count(b), sum(case when b.rating <> 'AGAIN' then 1 else 0 end)
                from BuiltInReviewLog b where b.userId in :ids and b.reviewedAt >= :from and b.undoneAt is null group by b.userId""", Object[].class)
                .setParameter("ids", ids).setParameter("from", from).getResultList())
            reviews.merge((UUID) r[0], new long[]{num(r[1]), num(r[2])}, (a, b) -> new long[]{a[0] + b[0], a[1] + b[1]});
        for (String jpql : List.of(
                "select r.user.id, max(r.reviewedAt) from AnkiReviewLog r where r.user.id in :ids and r.undoneAt is null group by r.user.id",
                "select b.userId, max(b.reviewedAt) from BuiltInReviewLog b where b.userId in :ids and b.undoneAt is null group by b.userId"))
            for (Object[] r : em.createQuery(jpql, Object[].class).setParameter("ids", ids).getResultList())
                lastReview.merge((UUID) r[0], (Instant) r[1], (a, b) -> a.isAfter(b) ? a : b);
        Map<UUID, Long> decks = grouped("select d.owner.id, count(d) from Deck d where d.owner.id in :ids and d.deletedAt is null group by d.owner.id", ids);
        Map<UUID, Instant> seen = new HashMap<>();
        for (Object[] r : em.createQuery("select v.userId, max(v.occurredAt) from VisitEvent v where v.userId in :ids group by v.userId", Object[].class)
                .setParameter("ids", ids).getResultList()) seen.put((UUID) r[0], (Instant) r[1]);
        return list.stream().map(u -> {
            long[] r = reviews.getOrDefault(u.getId(), new long[2]);
            return new UserRow(u.getId(), u.getEmail(), u.getDisplayName(), u.getRole().name(), u.getStatus().name(), u.getGoogleSub() != null,
                    u.getCreatedAt(), u.getLastLoginAt(), seen.get(u.getId()), lastReview.get(u.getId()), decks.getOrDefault(u.getId(), 0L), r[0], ratio(r[1], r[0]));
        }).toList();
    }

    private Map<UUID, Long> grouped(String jpql, List<UUID> ids) {
        Map<UUID, Long> result = new HashMap<>();
        for (Object[] r : em.createQuery(jpql, Object[].class).setParameter("ids", ids).getResultList()) result.put((UUID) r[0], num(r[1]));
        return result;
    }

    @Transactional(readOnly = true)
    public UserDetail user(UUID adminId, UUID userId) {
        requireAdmin(adminId);
        User user = users.findById(userId).orElseThrow(() -> ApiException.notFound("Không tìm thấy người dùng"));
        Instant from = since(90);
        // [reviewedAt, rating, answer ms or null]
        List<Object[]> events = new ArrayList<>();
        events.addAll(em.createQuery("select r.reviewedAt, r.rating, case when r.timeValid = true then r.responseTimeMs else null end from AnkiReviewLog r where r.user.id = :id and r.reviewedAt >= :from and r.undoneAt is null", Object[].class)
                .setParameter("id", userId).setParameter("from", from).getResultList());
        em.createQuery("select b.reviewedAt, b.rating from BuiltInReviewLog b where b.userId = :id and b.reviewedAt >= :from and b.undoneAt is null", Object[].class)
                .setParameter("id", userId).setParameter("from", from).getResultList().forEach(b -> events.add(new Object[]{b[0], b[1], null}));

        LocalDate today = today(), start30 = today.minusDays(29);
        Map<LocalDate, long[]> byDay = new TreeMap<>();
        for (int i = 0; i < 30; i++) byDay.put(start30.plusDays(i), new long[3]);
        Set<LocalDate> studied = new HashSet<>();
        long[] hours = new long[24], weekdays = new long[7];
        long answerMs = 0, answers = 0;
        for (Object[] e : events) {
            ZonedDateTime local = ((Instant) e[0]).atZone(ZONE);
            LocalDate day = local.toLocalDate();
            studied.add(day);
            long[] bucket = byDay.get(day);
            if (bucket == null) continue; // older than 30 days: counts toward the streak only
            boolean correct = !"AGAIN".equals(e[1].toString());
            bucket[0]++; if (correct) bucket[1]++;
            hours[local.getHour()]++;
            weekdays[local.getDayOfWeek().getValue() - 1]++;
            if (e[2] instanceof Number ms && ms.longValue() > 0 && ms.longValue() < 600_000) { answerMs += ms.longValue(); answers++; }
        }
        Map<LocalDate, Long> visits = new HashMap<>();
        Map<String, Long> sections = new HashMap<>();
        long visits30 = 0;
        for (Object[] v : em.createQuery("select v.occurredAt, v.section from VisitEvent v where v.userId = :id and v.occurredAt >= :from", Object[].class)
                .setParameter("id", userId).setParameter("from", start30.atStartOfDay(ZONE).toInstant()).getResultList()) {
            visits.merge(((Instant) v[0]).atZone(ZONE).toLocalDate(), 1L, Long::sum);
            sections.merge((String) v[1], 1L, Long::sum);
            visits30++;
        }
        int streak = 0;
        for (LocalDate d = studied.contains(today) ? today : today.minusDays(1); studied.contains(d); d = d.minusDays(1)) streak++;
        int activeDays = (int) studied.stream().filter(d -> !d.isBefore(start30)).count();
        List<Day> daily = byDay.entrySet().stream().map(e -> new Day(e.getKey(), visits.getOrDefault(e.getKey(), 0L), 0, 0,
                e.getValue()[0], e.getValue()[1], e.getValue()[0] > 0 ? 1 : 0, 0)).toList();
        long total = em.createQuery("select count(r) from AnkiReviewLog r where r.user.id = :id and r.undoneAt is null", Long.class).setParameter("id", userId).getSingleResult()
                + em.createQuery("select count(b) from BuiltInReviewLog b where b.userId = :id and b.undoneAt is null", Long.class).setParameter("id", userId).getSingleResult();
        var deckList = em.createQuery("select d from Deck d join fetch d.owner where d.owner.id = :id and d.deletedAt is null order by d.updatedAt desc", Deck.class)
                .setParameter("id", userId).setMaxResults(200).getResultList();
        List<Count> topSections = sections.entrySet().stream().sorted(Map.Entry.<String, Long>comparingByValue().reversed()).limit(8)
                .map(e -> new Count(e.getKey(), e.getValue())).toList();
        return new UserDetail(userRows(List.of(user)).getFirst(), total, activeDays, streak,
                answers == 0 ? null : answerMs / 1000.0 / answers, visits30, daily, hours, weekdays, topSections, deckRows(deckList));
    }

    @Transactional
    public UserRow updateUser(UUID adminId, UUID userId, UpdateUser request) {
        requireAdmin(adminId);
        if (adminId.equals(userId)) throw bad("Không thể tự đổi quyền hoặc khóa chính tài khoản của bạn");
        User user = em.find(User.class, userId, LockModeType.PESSIMISTIC_WRITE);
        if (user == null) throw ApiException.notFound("Không tìm thấy người dùng");
        try {
            if (request.role() != null) user.setRole(DomainTypes.Role.valueOf(request.role()));
            if (request.status() != null) {
                var status = DomainTypes.UserStatus.valueOf(request.status());
                if (status == DomainTypes.UserStatus.DISABLED) throw bad("Chỉ hỗ trợ ACTIVE hoặc LOCKED");
                user.setStatus(status);
            }
        } catch (IllegalArgumentException ex) { throw bad("Quyền hoặc trạng thái không hợp lệ"); }
        // Ends every session now; the access token already issued still works until it expires (at most 15 minutes).
        if (user.getStatus() != DomainTypes.UserStatus.ACTIVE)
            em.createQuery("update RefreshToken t set t.revokedAt = :now where t.user.id = :id and t.revokedAt is null")
                    .setParameter("now", Instant.now()).setParameter("id", userId).executeUpdate();
        return userRows(List.of(user)).getFirst();
    }

    // ---------- decks ----------
    @Transactional(readOnly = true)
    public DeckPage decks(UUID adminId, String query, String filter, String sort, int page) {
        requireAdmin(adminId);
        if (page < 0) throw bad("Trang không hợp lệ");
        String text = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        if (text.length() > 100) throw bad("Từ khóa tối đa 100 ký tự");
        String pattern = "%" + text.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
        String condition = switch (filter == null ? "all" : filter) {
            case "all" -> "";
            case "public" -> " and d.visibility = com.japaneselearning.japanese_learning_api.model.DomainTypes.Visibility.PUBLIC";
            case "shared" -> " and d.shareToken is not null";
            case "review" -> " and d.moderationStatus = 'UNDER_REVIEW'";
            case "removed" -> " and d.moderationStatus = 'REMOVED'";
            case "reported" -> " and exists (select 1 from DeckReport r where r.deckId = d.id and r.status = 'OPEN')";
            default -> throw bad("Bộ lọc không hợp lệ");
        };
        String where = " from Deck d join d.owner o where d.deletedAt is null" + condition
                + " and (lower(d.name) like :p escape '!' or lower(o.displayName) like :p escape '!' or lower(o.email) like :p escape '!')";
        String order = switch (sort == null ? "recent" : sort) {
            case "downloads" -> " order by d.downloadCount desc, d.id";
            case "cards" -> " order by d.cardCount desc, d.id";
            default -> " order by d.updatedAt desc, d.id";
        };
        long total = em.createQuery("select count(d)" + where, Long.class).setParameter("p", pattern).getSingleResult();
        var found = em.createQuery("select d" + where + order, Deck.class).setParameter("p", pattern)
                .setFirstResult(page * PAGE_SIZE).setMaxResults(PAGE_SIZE).getResultList();
        return new DeckPage(deckRows(found), page, (int) ((total + PAGE_SIZE - 1) / PAGE_SIZE), total);
    }

    private List<DeckRow> deckRows(List<Deck> list) {
        if (list.isEmpty()) return List.of();
        Map<UUID, Long> reports = new HashMap<>();
        for (Object[] r : em.createQuery("select r.deckId, count(r) from DeckReport r where r.deckId in :ids and r.status = 'OPEN' group by r.deckId", Object[].class)
                .setParameter("ids", list.stream().map(Deck::getId).toList()).getResultList()) reports.put((UUID) r[0], num(r[1]));
        return list.stream().map(d -> new DeckRow(d.getId(), d.getName(), d.getOwner().getId(), d.getOwner().getDisplayName(), d.getOwner().getEmail(),
                d.getSourceType().name(), d.getVisibility().name(), d.getModerationStatus(), d.getCardCount(), d.getDownloadCount(), d.getLibraryLevel(),
                d.getShareToken(), d.getCreatedAt(), d.getUpdatedAt(), d.getPublishedAt(), d.getRemovedReason(), reports.getOrDefault(d.getId(), 0L))).toList();
    }

    /** Takes a deck out of the public library; its share link keeps working. */
    @Transactional
    public void unlist(UUID adminId, UUID deckId) {
        requireAdmin(adminId);
        Deck deck = lockedDeck(deckId);
        deck.setVisibility(DomainTypes.Visibility.PRIVATE);
        deck.setPublishedAt(null);
    }

    /** Soft delete, the same as the owner deleting it: the row stays (deleted_at) and copies other people saved are untouched. */
    @Transactional
    public void delete(UUID adminId, UUID deckId) {
        requireAdmin(adminId);
        Deck deck = lockedDeck(deckId);
        deck.setDeletedAt(Instant.now());
        deck.setVisibility(DomainTypes.Visibility.PRIVATE);
        deck.setPublishedAt(null);
        deck.setShareToken(null);
        deck.setShareCode(null);
        deck.setShareExpiresAt(null);
        em.createQuery("update DeckReport r set r.status = :done, r.handledAt = :now, r.handledBy = :admin where r.deckId = :id and r.status = :open")
                .setParameter("done", DeckReport.ACTIONED).setParameter("now", Instant.now()).setParameter("admin", adminId)
                .setParameter("id", deckId).setParameter("open", DeckReport.OPEN).executeUpdate();
    }

    private Deck lockedDeck(UUID deckId) {
        Deck deck = em.find(Deck.class, deckId, LockModeType.PESSIMISTIC_WRITE);
        if (deck == null || deck.getDeletedAt() != null) throw ApiException.notFound("Không tìm thấy bộ thẻ");
        return deck;
    }

    // ---------- visits (public) ----------
    static final java.util.regex.Pattern SECTION = java.util.regex.Pattern.compile("[a-z0-9-]{1,30}(/[a-z0-9-]{1,30})?");
    static final java.util.regex.Pattern VISITOR = java.util.regex.Pattern.compile("[0-9a-fA-F-]{36}");

    @Transactional
    public void recordVisit(String visitorId, UUID userId, String section) {
        if (visitorId == null || !VISITOR.matcher(visitorId).matches()) throw bad("Mã khách không hợp lệ");
        String value = section == null ? "" : section.trim().toLowerCase(Locale.ROOT);
        var visit = new VisitEvent();
        visit.setId(UUID.randomUUID());
        visit.setVisitorId(visitorId.toLowerCase(Locale.ROOT));
        // A token in the path would deanonymise or leak a share link, so anything outside the plain pattern is "other".
        visit.setSection(SECTION.matcher(value).matches() ? value : "other");
        visit.setUserId(userId != null && users.existsById(userId) ? userId : null);
        visit.setOccurredAt(Instant.now());
        em.persist(visit);
    }
}
