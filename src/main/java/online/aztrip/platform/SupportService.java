package online.aztrip.platform;

import java.time.Instant;
import java.util.*;
import lombok.RequiredArgsConstructor;
import online.aztrip.audit.AuditService;
import online.aztrip.common.*;
import online.aztrip.notification.EmailService;
import online.aztrip.notification.NotificationService;
import online.aztrip.platform.PlatformDtos.*;
import online.aztrip.security.CurrentUser;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class SupportService {
  private final JdbcClient jdbc;
  private final NotificationService notifications;
  private final EmailService email;
  private final AuditService audit;

  private static final Set<String> CATEGORIES = Set.of("GENERAL", "BOOKING", "COMPLAINT", "TECHNICAL", "BILLING", "OTHER");
  private static final Set<String> STATUSES = Set.of("NEW", "IN_REVIEW", "WAITING_COMPANY", "WAITING_CUSTOMER", "RESOLVED", "CLOSED");

  private static final String SELECT =
      "t.id, t.code, t.subject, t.category, t.status, t.requester_type, t.name, t.company_id, c.brand_name, au.full_name AS assigned_name, t.created_at, t.updated_at";
  private static final String FROM = "support_tickets t LEFT JOIN companies c ON c.id = t.company_id LEFT JOIN users au ON au.id = t.assigned_admin";
  private static final RowMapper<TicketRow> ROW = (rs, n) -> new TicketRow(rs.getObject("id", UUID.class), rs.getString("code"), rs.getString("subject"), rs.getString("category"), rs.getString("status"), rs.getString("requester_type"),
      rs.getString("name"), rs.getObject("company_id", UUID.class), rs.getString("brand_name"), rs.getString("assigned_name"), rs.getTimestamp("created_at").toInstant(), rs.getTimestamp("updated_at").toInstant());

  private UUID open(String type, UUID userId, UUID companyId, UUID bookingId, String name, String mail, String phone, String subject, String message, String category) {
    String cat = category == null ? "GENERAL" : category;
    if (!CATEGORIES.contains(cat)) throw ApiException.invalid("category", "INVALID_CATEGORY", "Kateqoriya yanlışdır");
    UUID id = Ids.next();
    String code = jdbc.sql("SELECT 'SUP-' || nextval('ticket_code_seq')").query(String.class).single();
    jdbc.sql("INSERT INTO support_tickets (id, code, requester_type, user_id, company_id, booking_id, name, email, phone, subject, category) VALUES (:id, :code, :t, :u, :c, :b, :n, :e, :p, :s, :cat)")
        .param("id", id).param("code", code).param("t", type).param("u", userId).param("c", companyId).param("b", bookingId).param("n", name).param("e", Text.email(Text.blankToNull(mail)))
        .param("p", Text.phone(phone)).param("s", subject.trim()).param("cat", cat).update();
    message(id, "REQUESTER", userId, name, message, false);
    notifications.toAdmins("platform.support.view", "support.new", "Yeni dəstək müraciəti", code + " — " + subject, "/support/" + id);
    if (mail != null && !mail.isBlank()) email.queue(mail, "AzTrip dəstək: müraciətiniz qəbul edildi (" + code + ")", "Müraciətiniz qəbul edildi. Nömrə: " + code + ". Tezliklə cavab veriləcək.");
    return id;
  }

  private void message(UUID ticketId, String authorType, UUID authorId, String authorName, String body, boolean internal) {
    jdbc.sql("INSERT INTO support_messages (id, ticket_id, author_type, author_id, author_name, body, internal) VALUES (:id, :t, :at, :ai, :an, :b, :i)")
        .param("id", Ids.next()).param("t", ticketId).param("at", authorType).param("ai", authorId).param("an", authorName).param("b", body.trim()).param("i", internal).update();
    jdbc.sql("UPDATE support_tickets SET updated_at = now() WHERE id = :t").param("t", ticketId).update();
  }

  @Transactional
  public String publicContact(PublicContactRequest r) {
    if (r.email() == null && r.phone() == null) throw ApiException.invalid("email", "CONTACT_REQUIRED", "E-poçt və ya telefon göstərilməlidir");
    UUID user = CurrentUser.optional().map(p -> p.userId()).orElse(null);
    UUID id = open("GUEST", user, null, null, r.name().trim(), r.email(), r.phone(), r.subject(), r.message(), r.category());
    return jdbc.sql("SELECT code FROM support_tickets WHERE id = :i").param("i", id).query(String.class).single();
  }

  @Transactional
  public TicketDetail createForCustomer(TicketRequest r) {
    var p = CurrentUser.get();
    var u = jdbc.sql("SELECT COALESCE(NULLIF(full_name, ''), email), email, phone FROM users WHERE id = :u").param("u", p.userId()).query((rs, n) -> new String[] {rs.getString(1), rs.getString(2), rs.getString(3)}).single();
    if (r.bookingId() != null && jdbc.sql("SELECT 1 FROM bookings WHERE id = :b AND account_user_id = :u").param("b", r.bookingId()).param("u", p.userId()).query(Integer.class).optional().isEmpty())
      throw ApiException.invalid("bookingId", "BOOKING_NOT_FOUND", "Rezervasiya tapılmadı");
    UUID id = open("CUSTOMER", p.userId(), null, r.bookingId(), u[0], u[1], u[2], r.subject(), r.message(), r.category());
    return detail(id, false);
  }

  @Transactional
  public TicketDetail createForCompany(UUID companyId, TicketRequest r) {
    var p = CurrentUser.get();
    var u = jdbc.sql("SELECT full_name, email, phone FROM users WHERE id = :u").param("u", p.userId()).query((rs, n) -> new String[] {rs.getString(1), rs.getString(2), rs.getString(3)}).single();
    if (r.bookingId() != null && jdbc.sql("SELECT 1 FROM bookings WHERE id = :b AND company_id = :c").param("b", r.bookingId()).param("c", companyId).query(Integer.class).optional().isEmpty())
      throw ApiException.invalid("bookingId", "BOOKING_NOT_FOUND", "Rezervasiya tapılmadı");
    UUID id = open("COMPANY", p.userId(), companyId, r.bookingId(), u[0], u[1], u[2], r.subject(), r.message(), r.category());
    return detail(id, false);
  }

  @Transactional(readOnly = true)
  public PageResponse<TicketRow> list(UUID userId, UUID companyId, String status, String q, String category, UUID assignee, Paging paging) {
    SqlQuery query = new SqlQuery(SELECT, FROM);
    if (userId != null && companyId == null) query.where("t.user_id = :u AND t.company_id IS NULL", "u", userId);
    if (companyId != null) query.where("t.company_id = :c", "c", companyId);
    query.whereIf(status, "t.status = :s", "s");
    query.whereIf(category, "t.category = :cat", "cat");
    query.whereIf(assignee, "t.assigned_admin = :as", "as");
    if (q != null && !q.isBlank()) query.where("(lower(t.subject) LIKE :q OR lower(t.code) LIKE :q OR lower(t.name) LIKE :q)", "q", "%" + q.trim().toLowerCase() + "%");
    return query.page(jdbc, paging, "t.updated_at DESC, t.id", ROW);
  }

  @Transactional(readOnly = true)
  public TicketDetail detail(UUID id, boolean admin) {
    TicketRow t = jdbc.sql("SELECT " + SELECT + " FROM " + FROM + " WHERE t.id = :i").param("i", id).query(ROW).optional().orElseThrow(() -> ApiException.notFound("TICKET_NOT_FOUND", "Müraciət tapılmadı"));
    var extra = jdbc.sql("SELECT t.email, t.phone, t.booking_id, b.code FROM support_tickets t LEFT JOIN bookings b ON b.id = t.booking_id WHERE t.id = :i").param("i", id)
        .query((rs, n) -> new Object[] {rs.getString(1), rs.getString(2), rs.getObject(3, UUID.class), rs.getString(4)}).single();
    List<MessageView> messages = jdbc.sql("SELECT id, author_type, author_name, body, internal, created_at FROM support_messages WHERE ticket_id = :t AND (:admin OR internal = false) ORDER BY created_at, id").param("t", id).param("admin", admin)
        .query((rs, n) -> new MessageView(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4), rs.getBoolean(5), rs.getTimestamp(6).toInstant())).list();
    return new TicketDetail(t, (String) extra[0], (String) extra[1], (UUID) extra[2], (String) extra[3], messages);
  }

  /** The owner of the ticket (customer user or company) may read it; nobody else. */
  public void assertOwner(UUID id, UUID userId, UUID companyId) {
    boolean ok = companyId != null
        ? jdbc.sql("SELECT 1 FROM support_tickets WHERE id = :i AND company_id = :c").param("i", id).param("c", companyId).query(Integer.class).optional().isPresent()
        : jdbc.sql("SELECT 1 FROM support_tickets WHERE id = :i AND user_id = :u AND company_id IS NULL").param("i", id).param("u", userId).query(Integer.class).optional().isPresent();
    if (!ok) throw ApiException.notFound("TICKET_NOT_FOUND", "Müraciət tapılmadı");
  }

  @Transactional
  public TicketDetail reply(UUID id, MessageRequest r, boolean admin) {
    var t = jdbc.sql("SELECT status, user_id, email, code FROM support_tickets WHERE id = :i FOR UPDATE").param("i", id).query((rs, n) -> new Object[] {rs.getString(1), rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4)}).single();
    if ("CLOSED".equals(t[0])) throw ApiException.conflict("TICKET_CLOSED", "Müraciət bağlanıb");
    var p = CurrentUser.get();
    String name = jdbc.sql("SELECT full_name FROM users WHERE id = :u").param("u", p.userId()).query(String.class).single();
    if (admin) {
      message(id, "ADMIN", p.userId(), name, r.body(), r.internal());
      if (!r.internal()) {
        String company = jdbc.sql("SELECT company_id::text FROM support_tickets WHERE id = :i").param("i", id).query(String.class).optional().orElse(null);
        jdbc.sql("UPDATE support_tickets SET status = CASE WHEN status IN ('NEW','IN_REVIEW') THEN CASE WHEN company_id IS NULL THEN 'WAITING_CUSTOMER' ELSE 'WAITING_COMPANY' END ELSE status END WHERE id = :i").param("i", id).update();
        if (t[1] != null) notifications.toUser((UUID) t[1], company == null ? null : UUID.fromString(company), "support.reply", "Dəstəkdən cavab gəldi", (String) t[3], null);
        if (t[2] != null) email.queue((String) t[2], "AzTrip dəstək: cavab (" + t[3] + ")", r.body());
      }
    } else {
      message(id, p.companyId() != null ? "COMPANY" : "REQUESTER", p.userId(), name, r.body(), false);
      jdbc.sql("UPDATE support_tickets SET status = CASE WHEN status IN ('WAITING_COMPANY','WAITING_CUSTOMER','RESOLVED') THEN 'IN_REVIEW' ELSE status END WHERE id = :i").param("i", id).update();
      notifications.toAdmins("platform.support.view", "support.message", "Dəstək müraciətinə yeni mesaj", (String) t[3], "/support/" + id);
    }
    return detail(id, admin);
  }

  @Transactional
  public TicketDetail setStatus(UUID id, String status) {
    if (!STATUSES.contains(status)) throw ApiException.invalid("status", "INVALID_STATUS", "Status yanlışdır");
    int n = jdbc.sql("UPDATE support_tickets SET status = :s, updated_at = now(), closed_at = CASE WHEN :s IN ('RESOLVED','CLOSED') THEN now() ELSE NULL END WHERE id = :i").param("s", status).param("i", id).update();
    if (n == 0) throw ApiException.notFound("TICKET_NOT_FOUND", "Müraciət tapılmadı");
    audit.log("support.status", "TICKET", id, null, status);
    return detail(id, true);
  }

  @Transactional
  public TicketDetail assign(UUID id, UUID adminUserId) {
    if (adminUserId != null && jdbc.sql("SELECT 1 FROM platform_admins WHERE user_id = :u AND status = 'ACTIVE'").param("u", adminUserId).query(Integer.class).optional().isEmpty()) throw ApiException.invalid("adminUserId", "ADMIN_NOT_FOUND", "Admin tapılmadı");
    int n = jdbc.sql("UPDATE support_tickets SET assigned_admin = :a, status = CASE WHEN status = 'NEW' THEN 'IN_REVIEW' ELSE status END, updated_at = now() WHERE id = :i").param("a", adminUserId).param("i", id).update();
    if (n == 0) throw ApiException.notFound("TICKET_NOT_FOUND", "Müraciət tapılmadı");
    return detail(id, true);
  }
}
