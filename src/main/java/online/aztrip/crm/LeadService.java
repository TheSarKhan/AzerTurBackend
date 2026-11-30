package online.aztrip.crm;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;
import lombok.RequiredArgsConstructor;
import online.aztrip.audit.AuditService;
import online.aztrip.common.*;
import online.aztrip.crm.CrmDtos.*;
import online.aztrip.notification.NotificationService;
import online.aztrip.security.CurrentUser;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class LeadService {
  private final JdbcClient jdbc;
  private final CustomerService customers;
  private final AuditService audit;
  private final NotificationService notifications;

  public static final List<String> STATUSES = List.of("NEW", "CONTACTED", "REQUIREMENTS_DEFINED", "OFFER_SENT", "NEGOTIATION", "WON", "LOST");
  private static final Set<String> SOURCES = Set.of("MARKETPLACE_INQUIRY", "TRAVEL_REQUEST", "PHONE", "INSTAGRAM", "WHATSAPP", "OFFICE", "OTHER");
  public static final Set<String> LOST_REASONS = Set.of("PRICE_TOO_HIGH", "CHOSE_COMPETITOR", "NO_RESPONSE", "DATES_NOT_SUITABLE", "TRIP_CANCELLED", "OTHER");

  private static final String CARD_SELECT =
      "l.id, l.title, l.contact_name, l.contact_phone, l.status, l.source, l.assigned_member_id, au.full_name AS assigned_name, l.amount, l.currency, l.next_follow_up_at, l.expected_date, l.travelers, l.created_at, l.position";
  private static final String CARD_FROM = "leads l LEFT JOIN company_members am ON am.id = l.assigned_member_id LEFT JOIN users au ON au.id = am.user_id";

  private static final RowMapper<LeadCard> CARD = (rs, n) -> {
    Instant follow = rs.getTimestamp("next_follow_up_at") == null ? null : rs.getTimestamp("next_follow_up_at").toInstant();
    String status = rs.getString("status");
    boolean overdue = follow != null && follow.isBefore(Instant.now()) && !status.equals("WON") && !status.equals("LOST");
    return new LeadCard(rs.getObject("id", UUID.class), rs.getString("title"), rs.getString("contact_name"), rs.getString("contact_phone"), status, rs.getString("source"),
        rs.getObject("assigned_member_id", UUID.class), rs.getString("assigned_name"), rs.getBigDecimal("amount"), rs.getString("currency"), follow, overdue, rs.getObject("expected_date", LocalDate.class),
        (Integer) rs.getObject("travelers"), rs.getTimestamp("created_at").toInstant(), rs.getDouble("position"));
  };

  // ---------- create / update ----------
  @Transactional
  public LeadDetail create(UUID companyId, LeadRequest r) {
    String source = r.source() == null ? "OFFICE" : r.source();
    if (!SOURCES.contains(source)) throw ApiException.invalid("source", "INVALID_SOURCE", "Mənbə yanlışdır");
    if (r.contactPhone() == null && r.contactEmail() == null && r.customerId() == null) throw ApiException.invalid("contactPhone", "CONTACT_REQUIRED", "Telefon və ya e-poçt göstərilməlidir");
    UUID customerId = r.customerId();
    if (customerId != null) customers.overview(companyId, customerId);
    else customerId = customers.findOrCreate(companyId, r.contactName(), r.contactPhone(), r.contactEmail(), source.equals("MARKETPLACE_INQUIRY") ? "MARKETPLACE" : source.equals("TRAVEL_REQUEST") ? "TRAVEL_REQUEST" : source, null);
    customers.checkAssignee(companyId, r.assignedMemberId());
    UUID id = insert(companyId, customerId, r, source, "NEW", r.assignedMemberId() != null ? r.assignedMemberId() : currentMember());
    addActivity(id, companyId, "SYSTEM", "Müraciət yaradıldı", CurrentUser.optional().map(p -> p.userId()).orElse(null));
    audit.log("lead.created", "LEAD", id, companyId, r.title());
    return detail(companyId, id);
  }

  private UUID currentMember() {
    return CurrentUser.optional().map(p -> p.memberId()).orElse(null);
  }

  UUID insert(UUID companyId, UUID customerId, LeadRequest r, String source, String status, UUID assignee) {
    UUID id = Ids.next();
    Double max = jdbc.sql("SELECT max(position) FROM leads WHERE company_id = :c AND status = :s").param("c", companyId).param("s", status).query(Double.class).optional().orElse(null);
    jdbc.sql(
            """
            INSERT INTO leads (id, company_id, customer_id, title, contact_name, contact_phone, contact_email, source, status, assigned_member_id, interest, destination, travelers, expected_date,
              amount, currency, tour_id, next_follow_up_at, position, created_by)
            VALUES (:id, :c, :cu, :t, :n, :p, :e, :s, :st, :a, :i, :d, :tr, :ed, :am, :cur, :tour, :f, :pos, :by)
            """)
        .param("id", id).param("c", companyId).param("cu", customerId).param("t", r.title().trim()).param("n", r.contactName().trim()).param("p", Text.phone(r.contactPhone()))
        .param("e", Text.email(Text.blankToNull(r.contactEmail()))).param("s", source).param("st", status).param("a", assignee).param("i", Text.blankToNull(r.interest()))
        .param("d", Text.blankToNull(r.destination())).param("tr", r.travelers()).param("ed", r.expectedDate()).param("am", r.amount()).param("cur", r.currency())
        .param("tour", r.tourId()).param("f", r.nextFollowUpAt() == null ? null : java.sql.Timestamp.from(r.nextFollowUpAt())).param("pos", (max == null ? 0 : max) + 1024)
        .param("by", CurrentUser.optional().map(p -> p.userId()).orElse(null)).update();
    return id;
  }

  @Transactional
  public LeadDetail update(UUID companyId, UUID id, LeadRequest r) {
    detail(companyId, id);
    if (r.currency() != null && r.amount() == null) throw ApiException.invalid("amount", "AMOUNT_REQUIRED", "Məbləğ göstərilməlidir");
    customers.checkAssignee(companyId, r.assignedMemberId());
    jdbc.sql(
            """
            UPDATE leads SET title = :t, contact_name = :n, contact_phone = :p, contact_email = :e, interest = :i, destination = :d, travelers = :tr, expected_date = :ed,
              amount = :am, currency = :cur, tour_id = :tour, next_follow_up_at = :f, updated_at = now(), version = version + 1
            WHERE id = :id AND company_id = :c
            """)
        .param("t", r.title().trim()).param("n", r.contactName().trim()).param("p", Text.phone(r.contactPhone())).param("e", Text.email(Text.blankToNull(r.contactEmail())))
        .param("i", Text.blankToNull(r.interest())).param("d", Text.blankToNull(r.destination())).param("tr", r.travelers()).param("ed", r.expectedDate()).param("am", r.amount())
        .param("cur", r.currency()).param("tour", r.tourId()).param("f", r.nextFollowUpAt() == null ? null : java.sql.Timestamp.from(r.nextFollowUpAt())).param("id", id).param("c", companyId).update();
    if (r.assignedMemberId() != null) assign(companyId, id, r.assignedMemberId());
    audit.log("lead.updated", "LEAD", id, companyId, null);
    return detail(companyId, id);
  }

  @Transactional
  public void delete(UUID companyId, UUID id) {
    boolean hasBooking = jdbc.sql("SELECT booking_id IS NOT NULL FROM leads WHERE id = :id AND company_id = :c").param("id", id).param("c", companyId).query(Boolean.class).optional()
        .orElseThrow(() -> ApiException.notFound("LEAD_NOT_FOUND", "Müraciət tapılmadı"));
    if (hasBooking) throw ApiException.conflict("LEAD_HAS_BOOKING", "Rezervasiyaya çevrilmiş müraciət silinə bilməz");
    jdbc.sql("DELETE FROM leads WHERE id = :id AND company_id = :c").param("id", id).param("c", companyId).update();
    audit.log("lead.deleted", "LEAD", id, companyId, null);
  }

  // ---------- movement ----------
  @Transactional
  public LeadDetail move(UUID companyId, UUID id, MoveRequest r) {
    if (!STATUSES.contains(r.status())) throw ApiException.invalid("status", "INVALID_STATUS", "Status yanlışdır");
    var cur = jdbc.sql("SELECT status, booking_id FROM leads WHERE id = :id AND company_id = :c FOR UPDATE").param("id", id).param("c", companyId)
        .query((rs, n) -> new Object[] {rs.getString(1), rs.getObject(2)}).optional().orElseThrow(() -> ApiException.notFound("LEAD_NOT_FOUND", "Müraciət tapılmadı"));
    String from = (String) cur[0];
    if ("LOST".equals(r.status())) {
      if (r.lostReason() == null || !LOST_REASONS.contains(r.lostReason())) throw ApiException.invalid("lostReason", "LOST_REASON_REQUIRED", "İtirilmə səbəbi seçilməlidir");
    }
    if (cur[1] != null && !"WON".equals(r.status())) throw ApiException.conflict("LEAD_HAS_BOOKING", "Rezervasiyaya çevrilmiş müraciətin statusu dəyişdirilə bilməz");
    double position = position(companyId, r);
    boolean closing = "WON".equals(r.status()) || "LOST".equals(r.status());
    jdbc.sql(
            """
            UPDATE leads SET status = :s, position = :pos, lost_reason = :lr, lost_note = :ln,
              closed_at = CASE WHEN :closing THEN COALESCE(closed_at, now()) ELSE NULL END, updated_at = now(), version = version + 1
            WHERE id = :id AND company_id = :c
            """)
        .param("s", r.status()).param("pos", position).param("lr", "LOST".equals(r.status()) ? r.lostReason() : null).param("ln", "LOST".equals(r.status()) ? Text.blankToNull(r.lostNote()) : null)
        .param("closing", closing).param("id", id).param("c", companyId).update();
    if (!from.equals(r.status())) {
      addActivity(id, companyId, "STATUS_CHANGE", from + " → " + r.status() + ("LOST".equals(r.status()) ? " (" + r.lostReason() + ")" : ""), CurrentUser.optional().map(p -> p.userId()).orElse(null));
      audit.log("lead.moved", "LEAD", id, companyId, from + ">" + r.status());
    }
    return detail(companyId, id);
  }

  /** Fractional ordering: a card dropped between two neighbours gets the midpoint, so no mass renumbering. */
  private double position(UUID companyId, MoveRequest r) {
    Double before = r.beforeLeadId() == null ? null : jdbc.sql("SELECT position FROM leads WHERE id = :i AND company_id = :c AND status = :s").param("i", r.beforeLeadId()).param("c", companyId).param("s", r.status()).query(Double.class).optional().orElse(null);
    Double after = r.afterLeadId() == null ? null : jdbc.sql("SELECT position FROM leads WHERE id = :i AND company_id = :c AND status = :s").param("i", r.afterLeadId()).param("c", companyId).param("s", r.status()).query(Double.class).optional().orElse(null);
    if (before != null && after != null) return (before + after) / 2;
    if (before != null) return before - 512;
    if (after != null) return after + 512;
    Double max = jdbc.sql("SELECT max(position) FROM leads WHERE company_id = :c AND status = :s").param("c", companyId).param("s", r.status()).query(Double.class).optional().orElse(null);
    return (max == null ? 0 : max) + 1024;
  }

  @Transactional
  public LeadDetail assign(UUID companyId, UUID id, UUID memberId) {
    customers.checkAssignee(companyId, memberId);
    int n = jdbc.sql("UPDATE leads SET assigned_member_id = :m, updated_at = now() WHERE id = :id AND company_id = :c").param("m", memberId).param("id", id).param("c", companyId).update();
    if (n == 0) throw ApiException.notFound("LEAD_NOT_FOUND", "Müraciət tapılmadı");
    if (memberId != null) {
      UUID userId = jdbc.sql("SELECT user_id FROM company_members WHERE id = :m").param("m", memberId).query(UUID.class).single();
      String title = jdbc.sql("SELECT title FROM leads WHERE id = :i").param("i", id).query(String.class).single();
      if (!userId.equals(CurrentUser.optional().map(p -> p.userId()).orElse(null)))
        notifications.toUser(userId, companyId, "lead.assigned", "Sizə yeni müraciət təyin edildi", title, "/leads/" + id);
      addActivity(id, companyId, "ASSIGNMENT", "Məsul əməkdaş dəyişdi", CurrentUser.optional().map(p -> p.userId()).orElse(null));
    }
    return detail(companyId, id);
  }

  @Transactional
  public LeadDetail setFollowUp(UUID companyId, UUID id, Instant at) {
    int n = jdbc.sql("UPDATE leads SET next_follow_up_at = :f, updated_at = now() WHERE id = :id AND company_id = :c").param("f", at == null ? null : java.sql.Timestamp.from(at)).param("id", id).param("c", companyId).update();
    if (n == 0) throw ApiException.notFound("LEAD_NOT_FOUND", "Müraciət tapılmadı");
    return detail(companyId, id);
  }

  void addActivity(UUID leadId, UUID companyId, String kind, String body, UUID actor) {
    jdbc.sql("INSERT INTO lead_activities (id, lead_id, company_id, kind, body, actor_user_id) VALUES (:id, :l, :c, :k, :b, :a)").param("id", Ids.next()).param("l", leadId).param("c", companyId)
        .param("k", kind).param("b", body).param("a", actor).update();
  }

  @Transactional
  public LeadDetail addActivity(UUID companyId, UUID id, ActivityRequest r) {
    if (!Set.of("NOTE", "CALL", "MESSAGE", "MEETING").contains(r.kind())) throw ApiException.invalid("kind", "INVALID_KIND", "Fəaliyyət növü yanlışdır");
    detail(companyId, id);
    addActivity(id, companyId, r.kind(), r.body().trim(), CurrentUser.userId());
    jdbc.sql("UPDATE leads SET updated_at = now() WHERE id = :id").param("id", id).update();
    return detail(companyId, id);
  }

  // ---------- reads ----------
  @Transactional(readOnly = true)
  public LeadDetail detail(UUID companyId, UUID id) {
    LeadCard card = jdbc.sql("SELECT " + CARD_SELECT + " FROM " + CARD_FROM + " WHERE l.id = :id AND l.company_id = :c").param("id", id).param("c", companyId).query(CARD).optional()
        .orElseThrow(() -> ApiException.notFound("LEAD_NOT_FOUND", "Müraciət tapılmadı"));
    var extra = jdbc.sql("SELECT contact_email, customer_id, interest, destination, tour_id, lost_reason, lost_note, booking_id, travel_request_id, closed_at FROM leads WHERE id = :id").param("id", id)
        .query((rs, n) -> new Object[] {rs.getString(1), rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4), rs.getObject(5, UUID.class), rs.getString(6), rs.getString(7), rs.getObject(8, UUID.class),
            rs.getObject(9, UUID.class), rs.getTimestamp(10) == null ? null : rs.getTimestamp(10).toInstant()}).single();
    List<ActivityView> activities = jdbc.sql("SELECT a.id, a.kind, a.body, u.full_name, a.created_at FROM lead_activities a LEFT JOIN users u ON u.id = a.actor_user_id WHERE a.lead_id = :id ORDER BY a.created_at DESC LIMIT 200")
        .param("id", id).query((rs, n) -> new ActivityView(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4), rs.getTimestamp(5).toInstant())).list();
    List<TaskView> tasks = jdbc.sql(TaskService.SELECT + " WHERE t.lead_id = :id AND t.company_id = :c ORDER BY t.completed_at NULLS FIRST, t.due_at NULLS LAST").param("id", id).param("c", companyId).query(TaskService.ROW).list();
    return new LeadDetail(card, (String) extra[0], (UUID) extra[1], (String) extra[2], (String) extra[3], (UUID) extra[4], (String) extra[5], (String) extra[6], (UUID) extra[7], (UUID) extra[8], (Instant) extra[9], activities, tasks);
  }

  @Transactional(readOnly = true)
  public PageResponse<LeadCard> list(UUID companyId, String status, String source, UUID assignee, String q, Boolean overdue, Paging paging, String sort) {
    SqlQuery query = new SqlQuery(CARD_SELECT, CARD_FROM).where("l.company_id = :c", "c", companyId);
    query.whereIf(status, "l.status = :st", "st");
    query.whereIf(source, "l.source = :src", "src");
    query.whereIf(assignee, "l.assigned_member_id = :as", "as");
    if (q != null && !q.isBlank()) query.where("(lower(l.title) LIKE :q OR lower(l.contact_name) LIKE :q OR l.contact_phone LIKE :q)", "q", "%" + q.trim().toLowerCase() + "%");
    if (Boolean.TRUE.equals(overdue)) query.where("l.next_follow_up_at < now() AND l.status NOT IN ('WON','LOST')");
    String order = Sorts.order(sort, Map.of("createdAt", "l.created_at", "amount", "l.amount", "followUp", "l.next_follow_up_at", "title", "l.title"), "l.created_at DESC", "l.id");
    return query.page(jdbc, paging, order, CARD);
  }

  /** Kanban board: a page of cards per column, with the total count and value of the whole column. */
  @Transactional(readOnly = true)
  public Pipeline pipeline(UUID companyId, UUID assignee, String q, int perColumn) {
    int limit = Math.min(Math.max(perColumn, 1), 100);
    List<Column> columns = new ArrayList<>();
    Map<String, Long> counts = new HashMap<>();
    Map<String, List<Money>> totals = new HashMap<>();
    jdbc.sql("SELECT status, currency, count(*) AS n, COALESCE(sum(amount), 0) AS total FROM leads l WHERE l.company_id = :c AND (CAST(:a AS uuid) IS NULL OR l.assigned_member_id = CAST(:a AS uuid)) AND (CAST(:q AS text) IS NULL OR lower(l.title) LIKE CAST(:q AS text) OR lower(l.contact_name) LIKE CAST(:q AS text)) GROUP BY status, currency")
        .param("c", companyId).param("a", assignee).param("q", q == null || q.isBlank() ? null : "%" + q.trim().toLowerCase() + "%")
        .query((rs, n) -> {
          counts.merge(rs.getString(1), rs.getLong(3), Long::sum);
          if (rs.getString(2) != null) totals.computeIfAbsent(rs.getString(1), k -> new ArrayList<>()).add(new Money(rs.getString(2), rs.getBigDecimal(4)));
          return 0;
        }).list();
    for (String status : STATUSES) {
      List<LeadCard> cards = jdbc.sql("SELECT " + CARD_SELECT + " FROM " + CARD_FROM + " WHERE l.company_id = :c AND l.status = :s AND (CAST(:a AS uuid) IS NULL OR l.assigned_member_id = CAST(:a AS uuid)) AND (CAST(:q AS text) IS NULL OR lower(l.title) LIKE CAST(:q AS text) OR lower(l.contact_name) LIKE CAST(:q AS text)) ORDER BY l.position, l.id LIMIT :n")
          .param("c", companyId).param("s", status).param("a", assignee).param("q", q == null || q.isBlank() ? null : "%" + q.trim().toLowerCase() + "%").param("n", limit).query(CARD).list();
      long count = counts.getOrDefault(status, 0L);
      columns.add(new Column(status, count, totals.getOrDefault(status, List.of()), cards, count > cards.size()));
    }
    return new Pipeline(columns);
  }

  @Transactional(readOnly = true)
  public PageResponse<LeadCard> column(UUID companyId, String status, UUID assignee, Paging paging) {
    SqlQuery q = new SqlQuery(CARD_SELECT, CARD_FROM).where("l.company_id = :c", "c", companyId).where("l.status = :s", "s", status);
    q.whereIf(assignee, "l.assigned_member_id = :a", "a");
    return q.page(jdbc, paging, "l.position, l.id", CARD);
  }

  // ---------- public inquiry from marketplace ----------
  @Transactional
  public void inquiry(UUID companyId, String name, String phone, String email, String message, UUID tourId, UUID userId) {
    UUID customerId = customers.findOrCreate(companyId, name, phone, email, "MARKETPLACE", userId);
    String title = tourId == null ? "Marketplace sorğusu" : jdbc.sql("SELECT 'Sorğu: ' || title FROM tours WHERE id = :t AND company_id = :c").param("t", tourId).param("c", companyId).query(String.class).optional().orElse("Marketplace sorğusu");
    UUID id = insert(companyId, customerId, new LeadRequest(title, name, phone, email, customerId, "MARKETPLACE_INQUIRY", null, message, null, null, null, null, null, tourId, null), "MARKETPLACE_INQUIRY", "NEW", null);
    addActivity(id, companyId, "SYSTEM", "Marketplace vasitəsilə sorğu daxil oldu", null);
    notifications.toCompanyWithEmail(companyId, "leads.view", "lead.new", "Yeni müraciət", title + " — " + name, "/leads/" + id);
  }
}
