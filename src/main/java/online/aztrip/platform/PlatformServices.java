package online.aztrip.platform;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.*;
import lombok.RequiredArgsConstructor;
import online.aztrip.audit.AuditService;
import online.aztrip.common.*;
import online.aztrip.crm.CrmDtos.Money;
import online.aztrip.platform.PlatformDtos.*;
import online.aztrip.security.CurrentUser;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Content pages, FAQ, premium placements, audit log and the admin dashboard. */
@Service
@RequiredArgsConstructor
public class PlatformServices {
  private final JdbcClient jdbc;
  private final AuditService audit;

  // ---------------- content ----------------
  private static final RowMapper<PageView> PAGE = (rs, n) -> new PageView(rs.getObject("id", UUID.class), rs.getString("kind"), rs.getString("slug"), rs.getString("locale"), rs.getString("title"), rs.getString("body"),
      rs.getInt("position"), rs.getBoolean("published"), rs.getTimestamp("updated_at").toInstant());

  @Transactional(readOnly = true)
  public PageView publicPage(String kind, String slug, String locale) {
    return jdbc.sql("SELECT * FROM content_pages WHERE kind = :k AND slug = :s AND published AND locale IN (:l, 'az') ORDER BY (locale = :l) DESC LIMIT 1").param("k", kind.toUpperCase()).param("s", slug).param("l", locale == null ? "az" : locale)
        .query(PAGE).optional().orElseThrow(() -> ApiException.notFound("PAGE_NOT_FOUND", "Səhifə tapılmadı"));
  }

  @Transactional(readOnly = true)
  public List<PageView> publicPages(String kind, String locale) {
    return jdbc.sql("SELECT * FROM content_pages WHERE kind = :k AND published AND locale = :l ORDER BY position, title").param("k", kind.toUpperCase()).param("l", locale == null ? "az" : locale).query(PAGE).list();
  }

  @Transactional(readOnly = true)
  public List<FaqView> faq(String audience, String locale) {
    return jdbc.sql("SELECT * FROM faq_items WHERE published AND locale = :l AND (CAST(:a AS text) IS NULL OR audience IN (:a, 'GENERAL')) ORDER BY position, question").param("l", locale == null ? "az" : locale).param("a", audience == null || audience.isBlank() ? null : audience.toUpperCase())
        .query((rs, n) -> new FaqView(rs.getObject("id", UUID.class), rs.getString("locale"), rs.getString("audience"), rs.getString("question"), rs.getString("answer"), rs.getInt("position"), rs.getBoolean("published"))).list();
  }

  @Transactional(readOnly = true)
  public List<FaqView> adminFaq() {
    return jdbc.sql("SELECT * FROM faq_items ORDER BY locale, audience, position, question")
        .query((rs, n) -> new FaqView(rs.getObject("id", UUID.class), rs.getString("locale"), rs.getString("audience"), rs.getString("question"), rs.getString("answer"), rs.getInt("position"), rs.getBoolean("published"))).list();
  }

  @Transactional(readOnly = true)
  public List<PageView> adminPages() {
    return jdbc.sql("SELECT * FROM content_pages ORDER BY kind, position, slug").query(PAGE).list();
  }

  @Transactional
  public PageView savePage(UUID id, PageRequest r) {
    if (!Set.of("LEGAL", "INFO", "FAQ").contains(r.kind())) throw ApiException.invalid("kind", "INVALID_KIND", "Növ yanlışdır");
    String locale = r.locale() == null ? "az" : r.locale();
    UUID pid = id == null ? Ids.next() : id;
    if (id == null)
      jdbc.sql("INSERT INTO content_pages (id, kind, slug, locale, title, body, position, published, updated_by) VALUES (:id, :k, :s, :l, :t, :b, :p, :pub, :u)")
          .param("id", pid).param("k", r.kind()).param("s", Text.slugify(r.slug())).param("l", locale).param("t", r.title().trim()).param("b", r.body()).param("p", r.position()).param("pub", r.published()).param("u", CurrentUser.userId()).update();
    else {
      int n = jdbc.sql("UPDATE content_pages SET title = :t, body = :b, position = :p, published = :pub, updated_by = :u, updated_at = now() WHERE id = :id").param("t", r.title().trim()).param("b", r.body()).param("p", r.position()).param("pub", r.published()).param("u", CurrentUser.userId()).param("id", pid).update();
      if (n == 0) throw ApiException.notFound("PAGE_NOT_FOUND", "Səhifə tapılmadı");
    }
    audit.log("content.page_saved", "PAGE", pid, null, r.slug());
    return jdbc.sql("SELECT * FROM content_pages WHERE id = :i").param("i", pid).query(PAGE).single();
  }

  @Transactional
  public FaqView saveFaq(UUID id, FaqRequest r) {
    String audience = r.audience() == null ? "GENERAL" : r.audience();
    if (!Set.of("GENERAL", "CUSTOMER", "COMPANY").contains(audience)) throw ApiException.invalid("audience", "INVALID_AUDIENCE", "Auditoriya yanlışdır");
    UUID fid = id == null ? Ids.next() : id;
    if (id == null) jdbc.sql("INSERT INTO faq_items (id, locale, audience, question, answer, position, published) VALUES (:id, :l, :a, :q, :an, :p, :pub)").param("id", fid).param("l", r.locale() == null ? "az" : r.locale()).param("a", audience).param("q", r.question().trim()).param("an", r.answer()).param("p", r.position()).param("pub", r.published()).update();
    else if (jdbc.sql("UPDATE faq_items SET audience = :a, question = :q, answer = :an, position = :p, published = :pub, updated_at = now() WHERE id = :id").param("a", audience).param("q", r.question().trim()).param("an", r.answer()).param("p", r.position()).param("pub", r.published()).param("id", fid).update() == 0)
      throw ApiException.notFound("FAQ_NOT_FOUND", "Sual tapılmadı");
    audit.log("content.faq_saved", "FAQ", fid, null, null);
    return jdbc.sql("SELECT * FROM faq_items WHERE id = :i").param("i", fid).query((rs, n) -> new FaqView(rs.getObject("id", UUID.class), rs.getString("locale"), rs.getString("audience"), rs.getString("question"), rs.getString("answer"), rs.getInt("position"), rs.getBoolean("published"))).single();
  }

  @Transactional
  public void deleteFaq(UUID id) {
    jdbc.sql("DELETE FROM faq_items WHERE id = :i").param("i", id).update();
    audit.log("content.faq_deleted", "FAQ", id, null, null);
  }

  // ---------------- promotions ----------------
  private static final String PROMO_SELECT =
      "p.id, p.kind, p.company_id, c.brand_name, p.tour_id, t.title AS tour_title, p.title, p.subtitle, p.image_file_id, p.link_url, p.starts_at, p.ends_at, p.priority, p.status, p.price, p.currency, p.note, "
          + "(p.status = 'ACTIVE' AND now() BETWEEN p.starts_at AND p.ends_at) AS live";
  private static final String PROMO_FROM = "promotions p LEFT JOIN companies c ON c.id = p.company_id LEFT JOIN tours t ON t.id = p.tour_id";
  private static final RowMapper<PromotionView> PROMO = (rs, n) -> new PromotionView(rs.getObject("id", UUID.class), rs.getString("kind"), rs.getObject("company_id", UUID.class), rs.getString("brand_name"), rs.getObject("tour_id", UUID.class),
      rs.getString("tour_title"), rs.getString("title"), rs.getString("subtitle"), rs.getObject("image_file_id", UUID.class), rs.getString("link_url"), rs.getTimestamp("starts_at").toInstant(), rs.getTimestamp("ends_at").toInstant(),
      rs.getInt("priority"), rs.getString("status"), rs.getBigDecimal("price"), rs.getString("currency"), rs.getString("note"), rs.getBoolean("live"));

  @Transactional(readOnly = true)
  public PageResponse<PromotionView> promotions(String kind, String status, Paging paging) {
    SqlQuery q = new SqlQuery(PROMO_SELECT, PROMO_FROM);
    q.whereIf(kind, "p.kind = :k", "k");
    q.whereIf(status, "p.status = :s", "s");
    return q.page(jdbc, paging, "p.starts_at DESC, p.id", PROMO);
  }

  @Transactional
  public PromotionView savePromotion(UUID id, PromotionRequest r) {
    if (!Set.of("FEATURED_TOUR", "SPONSORED_SEARCH", "HOME_BANNER", "COMPANY_PLACEMENT").contains(r.kind())) throw ApiException.invalid("kind", "INVALID_KIND", "Növ yanlışdır");
    if (!r.endsAt().isAfter(r.startsAt())) throw ApiException.invalid("endsAt", "INVALID_RANGE", "Bitmə vaxtı başlanğıcdan sonra olmalıdır");
    String status = r.status() == null ? "ACTIVE" : r.status();
    if (!Set.of("DRAFT", "ACTIVE", "PAUSED", "ENDED").contains(status)) throw ApiException.invalid("status", "INVALID_STATUS", "Status yanlışdır");
    if (Set.of("FEATURED_TOUR", "SPONSORED_SEARCH").contains(r.kind()) && r.tourId() == null) throw ApiException.invalid("tourId", "TOUR_REQUIRED", "Tur seçilməlidir");
    if (r.kind().equals("HOME_BANNER") && (r.title() == null || r.title().isBlank())) throw ApiException.invalid("title", "TITLE_REQUIRED", "Başlıq tələb olunur");
    UUID companyId = r.companyId();
    if (r.tourId() != null) companyId = jdbc.sql("SELECT company_id FROM tours WHERE id = :t").param("t", r.tourId()).query(UUID.class).optional().orElseThrow(() -> ApiException.invalid("tourId", "TOUR_NOT_FOUND", "Tur tapılmadı"));
    UUID pid = id == null ? Ids.next() : id;
    var spec = id == null
        ? jdbc.sql("INSERT INTO promotions (id, kind, company_id, tour_id, title, subtitle, image_file_id, link_url, starts_at, ends_at, priority, status, price, currency, note, created_by) VALUES (:id, :k, :c, :t, :ti, :su, :img, :lk, :s, :e, :pr, :st, :pc, :cur, :n, :by)")
        : jdbc.sql("UPDATE promotions SET kind = :k, company_id = :c, tour_id = :t, title = :ti, subtitle = :su, image_file_id = :img, link_url = :lk, starts_at = :s, ends_at = :e, priority = :pr, status = :st, price = :pc, currency = :cur, note = :n WHERE id = :id");
    int n = spec.param("id", pid).param("k", r.kind()).param("c", companyId).param("t", r.tourId()).param("ti", Text.blankToNull(r.title())).param("su", Text.blankToNull(r.subtitle())).param("img", r.imageFileId())
        .param("lk", Text.blankToNull(r.linkUrl())).param("s", java.sql.Timestamp.from(r.startsAt())).param("e", java.sql.Timestamp.from(r.endsAt())).param("pr", r.priority()).param("st", status).param("pc", r.price())
        .param("cur", r.currency()).param("n", Text.blankToNull(r.note())).param("by", id == null ? CurrentUser.userId() : null).update();
    if (n == 0) throw ApiException.notFound("PROMOTION_NOT_FOUND", "Yerləşdirmə tapılmadı");
    audit.log("promotion.saved", "PROMOTION", pid, companyId, r.kind());
    return jdbc.sql("SELECT " + PROMO_SELECT + " FROM " + PROMO_FROM + " WHERE p.id = :i").param("i", pid).query(PROMO).single();
  }

  @Transactional
  public void deletePromotion(UUID id) {
    jdbc.sql("DELETE FROM promotions WHERE id = :i").param("i", id).update();
    audit.log("promotion.deleted", "PROMOTION", id, null, null);
  }

  // ---------------- audit ----------------
  @Transactional(readOnly = true)
  public PageResponse<AuditRow> audit(UUID companyId, UUID actor, String action, String entityType, String entityId, LocalDate from, LocalDate to, Paging paging) {
    SqlQuery q = new SqlQuery("a.id, a.actor_user_id, u.full_name, a.actor_type, a.company_id, c.brand_name, a.action, a.entity_type, a.entity_id, a.ip, a.detail, a.created_at",
        "audit_logs a LEFT JOIN users u ON u.id = a.actor_user_id LEFT JOIN companies c ON c.id = a.company_id");
    q.whereIf(companyId, "a.company_id = :c", "c");
    q.whereIf(actor, "a.actor_user_id = :u", "u");
    if (action != null && !action.isBlank()) q.where("a.action LIKE :a", "a", action.replace("%", "").replace("_", "\\_") + "%");
    q.whereIf(entityType, "a.entity_type = :et", "et");
    q.whereIf(entityId, "a.entity_id = :eid", "eid");
    if (from != null) q.where("a.created_at >= :f", "f", java.sql.Timestamp.from(from.atStartOfDay().toInstant(ZoneOffset.UTC)));
    if (to != null) q.where("a.created_at < :t", "t", java.sql.Timestamp.from(to.plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC)));
    return q.page(jdbc, paging, "a.created_at DESC, a.id", (rs, n) -> new AuditRow(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4), rs.getObject(5, UUID.class), rs.getString(6), rs.getString(7), rs.getString(8),
        rs.getString(9), rs.getString(10), rs.getString(11), rs.getTimestamp(12).toInstant()));
  }

  // ---------------- admin dashboard / lists ----------------
  private List<Money> money(String sql, Object... kv) {
    var spec = jdbc.sql(sql);
    for (int i = 0; i < kv.length; i += 2) spec = spec.param((String) kv[i], kv[i + 1]);
    return spec.query((rs, n) -> new Money(rs.getString(1), rs.getBigDecimal(2))).list();
  }

  private long count(String sql, Object... kv) {
    var spec = jdbc.sql(sql);
    for (int i = 0; i < kv.length; i += 2) spec = spec.param((String) kv[i], kv[i + 1]);
    return spec.query(Long.class).single();
  }

  @Transactional(readOnly = true)
  public AdminDashboard dashboard(LocalDate from, LocalDate to) {
    if (to == null) to = LocalDate.now();
    if (from == null) from = to.minusDays(29);
    if (to.isBefore(from)) throw ApiException.invalid("to", "INVALID_RANGE", "Bitmə tarixi başlanğıcdan əvvəl ola bilməz");
    var f = java.sql.Timestamp.from(from.atStartOfDay().toInstant(ZoneOffset.UTC));
    var t = java.sql.Timestamp.from(to.plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC));
    String market = "source IN ('MARKETPLACE','TRAVEL_REQUEST') AND status NOT IN ('CANCELLED','REJECTED','EXPIRED')";
    List<Money> gmv = money("SELECT currency, sum(total) FROM bookings WHERE " + market + " AND created_at >= :f AND created_at < :t GROUP BY currency ORDER BY currency", "f", f, "t", t);
    List<Money> accrued = money("SELECT currency, sum(amount) FROM commission_records WHERE status IN ('ACCRUED','PARTIALLY_PAID','PAID','OVERDUE') AND accrued_at >= :f AND accrued_at < :t GROUP BY currency ORDER BY currency", "f", f, "t", t);
    List<Money> collected = money("SELECT s.currency, sum(sp.amount) FROM settlement_payments sp JOIN settlements s ON s.id = sp.settlement_id WHERE sp.paid_at >= :f AND sp.paid_at < :t GROUP BY s.currency ORDER BY s.currency", "f", f, "t", t);
    List<Money> outstanding = money("SELECT currency, sum(amount - paid_amount) FROM commission_records WHERE status IN ('ACCRUED','PARTIALLY_PAID','OVERDUE') GROUP BY currency ORDER BY currency");
    Map<LocalDate, Long> counts = new HashMap<>();
    Map<LocalDate, List<Money>> gmvByDay = new HashMap<>();
    jdbc.sql("SELECT created_at::date, count(*) FROM bookings WHERE source IN ('MARKETPLACE','TRAVEL_REQUEST') AND created_at >= :f AND created_at < :t GROUP BY 1").param("f", f).param("t", t).query((rs, n) -> { counts.put(rs.getObject(1, LocalDate.class), rs.getLong(2)); return 0; }).list();
    jdbc.sql("SELECT created_at::date, currency, sum(total) FROM bookings WHERE " + market + " AND created_at >= :f AND created_at < :t GROUP BY 1, 2").param("f", f).param("t", t)
        .query((rs, n) -> { gmvByDay.computeIfAbsent(rs.getObject(1, LocalDate.class), k -> new ArrayList<>()).add(new Money(rs.getString(2), rs.getBigDecimal(3))); return 0; }).list();
    String tourists = "FROM users u WHERE u.user_type = 'CUSTOMER' AND u.deleted_at IS NULL";
    Map<LocalDate, Long> signups = new HashMap<>();
    jdbc.sql("SELECT u.created_at::date, count(*) " + tourists + " AND u.created_at >= :f AND u.created_at < :t GROUP BY 1").param("f", f).param("t", t).query((rs, n) -> { signups.put(rs.getObject(1, LocalDate.class), rs.getLong(2)); return 0; }).list();
    CustomerStats stats = new CustomerStats(count("SELECT count(*) " + tourists + " AND u.created_at >= :f AND u.created_at < :t", "f", f, "t", t),
        count("SELECT count(*) " + tourists + " AND u.email_verified_at IS NOT NULL"), count("SELECT count(*) " + tourists + " AND u.google_sub IS NOT NULL"),
        count("SELECT count(*) " + tourists + " AND EXISTS (SELECT 1 FROM bookings b WHERE b.account_user_id = u.id)"));
    List<DayPoint> series = new ArrayList<>();
    for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) series.add(new DayPoint(d, counts.getOrDefault(d, 0L), signups.getOrDefault(d, 0L), gmvByDay.getOrDefault(d, List.of())));
    List<StatusCount> companies = jdbc.sql("SELECT status, count(*) FROM companies GROUP BY status ORDER BY status").query((rs, n) -> new StatusCount(rs.getString(1), rs.getLong(2))).list();
    return new AdminDashboard(from, to, gmv, accrued, collected, outstanding, count("SELECT count(*) FROM companies WHERE status = 'APPROVED'"), count("SELECT count(*) FROM companies WHERE status IN ('PENDING_REVIEW','UNDER_REVIEW')"),
        count("SELECT count(*) FROM tours WHERE status = 'PUBLISHED'"), count("SELECT count(*) FROM tours WHERE status = 'PENDING_REVIEW'"), count("SELECT count(*) FROM bookings WHERE created_at >= :f AND created_at < :t", "f", f, "t", t),
        count("SELECT count(*) FROM bookings WHERE source IN ('MARKETPLACE','TRAVEL_REQUEST') AND created_at >= :f AND created_at < :t", "f", f, "t", t), count("SELECT count(*) " + tourists),
        count("SELECT count(*) FROM travel_requests WHERE status IN ('OPEN','OFFERS_RECEIVED')"), count("SELECT count(*) FROM support_tickets WHERE status NOT IN ('RESOLVED','CLOSED')"), series, companies, stats);
  }

  @Transactional(readOnly = true)
  public PageResponse<AdminCustomerRow> customers(String q, String status, Paging paging) {
    SqlQuery query = new SqlQuery("u.id, COALESCE(NULLIF(u.full_name, ''), u.email) AS full_name, u.email, u.phone, u.status, u.email_verified_at, (SELECT count(*) FROM bookings b WHERE b.account_user_id = u.id) AS bookings, u.created_at, u.last_login_at", "users u")
        .where("u.user_type = 'CUSTOMER' AND u.deleted_at IS NULL");
    query.whereIf(status, "u.status = :s", "s");
    if (q != null && !q.isBlank()) query.where("(lower(u.full_name) LIKE :q OR lower(u.email) LIKE :q OR u.phone LIKE :q)", "q", "%" + q.trim().toLowerCase() + "%");
    return query.page(jdbc, paging, "u.created_at DESC, u.id", (rs, n) -> new AdminCustomerRow(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5),
        rs.getTimestamp(6) == null ? null : rs.getTimestamp(6).toInstant(), rs.getLong(7), rs.getTimestamp(8).toInstant(), rs.getTimestamp(9) == null ? null : rs.getTimestamp(9).toInstant()));
  }

  @Transactional
  public void setCustomerStatus(UUID userId, String status) {
    if (!Set.of("ACTIVE", "DISABLED").contains(status)) throw ApiException.invalid("status", "INVALID_STATUS", "Status yanlışdır");
    int n = jdbc.sql("UPDATE users SET status = :s, updated_at = now() WHERE id = :u AND user_type = 'CUSTOMER'").param("s", status).param("u", userId).update();
    if (n == 0) throw ApiException.notFound("USER_NOT_FOUND", "İstifadəçi tapılmadı");
    if ("DISABLED".equals(status)) jdbc.sql("UPDATE refresh_tokens SET revoked_at = now() WHERE user_id = :u AND revoked_at IS NULL").param("u", userId).update();
    audit.log("customer.status", "USER", userId, null, status);
  }

  /** Marketplace bookings are visible to the platform; off-platform company bookings need the exceptional-access permission and are audited. */
  @Transactional
  public PageResponse<AdminBookingRow> bookings(String status, String source, UUID companyId, String q, Paging paging) {
    boolean privateAccess = CurrentUser.has("platform.private_data.access");
    SqlQuery query = new SqlQuery("b.id, b.code, c.brand_name, b.company_id, b.service_title, b.contact_name, b.status, b.payment_status, b.source, b.currency, b.total, b.commission_amount, b.created_at",
        "bookings b JOIN companies c ON c.id = b.company_id");
    if (source != null && !source.isBlank() && !Set.of("MARKETPLACE", "TRAVEL_REQUEST").contains(source)) {
      if (!privateAccess) throw ApiException.forbidden("PRIVATE_DATA", "Şirkətlərin daxili rezervasiyalarına giriş icazəsi yoxdur");
      audit.log("admin.private_bookings_viewed", "BOOKING", null, companyId, source);
      query.where("b.source = :src", "src", source);
    } else query.where(source != null && !source.isBlank() ? "b.source = :src" : "b.source IN ('MARKETPLACE','TRAVEL_REQUEST')").param("src", source);
    query.whereIf(status, "b.status = :st", "st");
    query.whereIf(companyId, "b.company_id = :c", "c");
    if (q != null && !q.isBlank()) query.where("(lower(b.code) LIKE :q OR lower(b.contact_name) LIKE :q OR b.contact_phone LIKE :q)", "q", "%" + q.trim().toLowerCase() + "%");
    return query.page(jdbc, paging, "b.created_at DESC, b.id", (rs, n) -> new AdminBookingRow(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getObject(4, UUID.class), rs.getString(5), rs.getString(6), rs.getString(7), rs.getString(8),
        rs.getString(9), rs.getString(10), rs.getBigDecimal(11), rs.getBigDecimal(12), rs.getTimestamp(13).toInstant()));
  }
}
