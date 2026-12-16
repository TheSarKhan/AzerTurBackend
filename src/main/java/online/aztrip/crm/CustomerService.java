package online.aztrip.crm;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;
import lombok.RequiredArgsConstructor;
import online.aztrip.audit.AuditService;
import online.aztrip.common.*;
import online.aztrip.crm.CrmDtos.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class CustomerService {
  private final JdbcClient jdbc;
  private final AuditService audit;

  private static final Set<String> SOURCES = Set.of("MARKETPLACE", "PHONE", "INSTAGRAM", "WHATSAPP", "OFFICE", "TRAVEL_REQUEST", "QUOTATION", "OTHER");

  private static String searchText(String name, String phone, String email) {
    return Text.fold(String.join(" ", name == null ? "" : name, phone == null ? "" : phone, email == null ? "" : email));
  }

  /** Reuses an existing customer of the company when the phone or e-mail matches, so one person is one record. */
  @Transactional
  public UUID findOrCreate(UUID companyId, String name, String phone, String email, String source, UUID userId) {
    String p = Text.phone(phone);
    String e = Text.email(Text.blankToNull(email));
    UUID existing = null;
    if (p != null) existing = jdbc.sql("SELECT id FROM customers WHERE company_id = :c AND phone = :p AND deleted_at IS NULL ORDER BY created_at LIMIT 1").param("c", companyId).param("p", p).query(UUID.class).optional().orElse(null);
    if (existing == null && e != null) existing = jdbc.sql("SELECT id FROM customers WHERE company_id = :c AND lower(email) = :e AND deleted_at IS NULL ORDER BY created_at LIMIT 1").param("c", companyId).param("e", e).query(UUID.class).optional().orElse(null);
    if (existing != null) {
      if (userId != null) refreshFromOwner(existing, name, p, userId);
      jdbc.sql("UPDATE customers SET email = COALESCE(email, :e), phone = COALESCE(phone, :p), user_id = COALESCE(user_id, :u), updated_at = now() WHERE id = :id")
          .param("e", e).param("p", p).param("u", userId).param("id", existing).update();
      return existing;
    }
    UUID id = Ids.next();
    jdbc.sql("INSERT INTO customers (id, company_id, full_name, phone, email, source, user_id, search_text) VALUES (:id, :c, :n, :p, :e, :s, :u, :t)")
        .param("id", id).param("c", companyId).param("n", Text.name(name)).param("p", p).param("e", e).param("s", SOURCES.contains(source) ? source : "OTHER").param("u", userId)
        .param("t", searchText(name, p, e)).update();
    return id;
  }

  /**
   * What the customer types in their own newest request is the current name and phone, e.g. after they deleted the account and
   * signed up again. A card that belongs to another living account is left alone, and so are the names on older bookings.
   */
  private void refreshFromOwner(UUID id, String name, String phone, UUID userId) {
    if (name == null || name.isBlank()) return;
    int changed = jdbc.sql(
            """
            UPDATE customers SET full_name = :n, phone = COALESCE(:p, phone), user_id = :u, updated_at = now() WHERE id = :id
              AND (user_id IS NULL OR user_id = :u OR EXISTS (SELECT 1 FROM users x WHERE x.id = customers.user_id AND x.deleted_at IS NOT NULL))
            """)
        .param("n", Text.name(name)).param("p", phone).param("u", userId).param("id", id).update();
    if (changed == 0) return;
    var now = jdbc.sql("SELECT full_name, phone, email FROM customers WHERE id = :id").param("id", id).query((rs, n) -> new String[] {rs.getString(1), rs.getString(2), rs.getString(3)}).single();
    jdbc.sql("UPDATE customers SET search_text = :t WHERE id = :id").param("t", searchText(now[0], now[1], now[2])).param("id", id).update();
  }

  /** A different customer of the same company with this phone or e-mail, if any. */
  private void rejectDuplicate(UUID companyId, String phone, String email, UUID selfId) {
    if (phone != null) {
      var d = jdbc.sql("SELECT id, full_name FROM customers WHERE company_id = :c AND phone = :p AND deleted_at IS NULL AND (CAST(:x AS uuid) IS NULL OR id <> CAST(:x AS uuid)) ORDER BY created_at LIMIT 1")
          .param("c", companyId).param("p", phone).param("x", selfId).query((rs, n) -> new String[] {rs.getString(1), rs.getString(2)}).optional();
      if (d.isPresent()) throw duplicate("telefon nömrəsi", d.get());
    }
    if (email != null) {
      var d = jdbc.sql("SELECT id, full_name FROM customers WHERE company_id = :c AND lower(email) = :e AND deleted_at IS NULL AND (CAST(:x AS uuid) IS NULL OR id <> CAST(:x AS uuid)) ORDER BY created_at LIMIT 1")
          .param("c", companyId).param("e", email).param("x", selfId).query((rs, n) -> new String[] {rs.getString(1), rs.getString(2)}).optional();
      if (d.isPresent()) throw duplicate("e-poçt", d.get());
    }
  }

  private static ApiException duplicate(String what, String[] existing) {
    return new ApiException(org.springframework.http.HttpStatus.CONFLICT, "DUPLICATE_CUSTOMER", "Bu " + what + " ilə müştəri artıq var: " + existing[1], Map.of("existingId", existing[0], "existingName", existing[1]));
  }

  @Transactional
  public CustomerOverview create(UUID companyId, CustomerRequest r) {
    return create(companyId, r, false);
  }

  /** `force` skips the duplicate guard for the rare case of two real people sharing a number (a family phone). */
  @Transactional
  public CustomerOverview create(UUID companyId, CustomerRequest r, boolean force) {
    String source = r.source() == null ? "OFFICE" : r.source();
    if (!SOURCES.contains(source)) throw ApiException.invalid("source", "INVALID_SOURCE", "Mənbə yanlışdır");
    if (r.phone() == null && r.email() == null) throw ApiException.invalid("phone", "CONTACT_REQUIRED", "Telefon və ya e-poçt göstərilməlidir");
    UUID id = Ids.next();
    String p = Text.requirePhone("phone", r.phone());
    String e = Text.email(Text.blankToNull(r.email()));
    String name = Text.name(r.fullName());
    if (p == null && e == null) throw ApiException.invalid("phone", "CONTACT_REQUIRED", "Telefon və ya e-poçt göstərilməlidir");
    if (!force) rejectDuplicate(companyId, p, e, null);
    checkAssignee(companyId, r.assignedMemberId());
    jdbc.sql("INSERT INTO customers (id, company_id, full_name, phone, email, birth_date, source, assigned_member_id, notes, search_text) VALUES (:id, :c, :n, :p, :e, :b, :s, :a, :notes, :t)")
        .param("id", id).param("c", companyId).param("n", name).param("p", p).param("e", e).param("b", Text.requireBirthDate("birthDate", r.birthDate(), 18)).param("s", source)
        .param("a", r.assignedMemberId()).param("notes", Text.blankToNull(r.notes())).param("t", searchText(name, p, e)).update();
    audit.log("customer.created", "CUSTOMER", id, companyId, r.fullName());
    return overview(companyId, id);
  }

  public void checkAssignee(UUID companyId, UUID memberId) {
    if (memberId == null) return;
    boolean ok = jdbc.sql("SELECT 1 FROM company_members WHERE id = :m AND company_id = :c AND status = 'ACTIVE'").param("m", memberId).param("c", companyId).query(Integer.class).optional().isPresent();
    if (!ok) throw ApiException.invalid("assignedMemberId", "MEMBER_NOT_FOUND", "Məsul əməkdaş tapılmadı");
  }

  @Transactional
  public CustomerOverview update(UUID companyId, UUID id, CustomerRequest r) {
    return update(companyId, id, r, false);
  }

  @Transactional
  public CustomerOverview update(UUID companyId, UUID id, CustomerRequest r, boolean force) {
    overview(companyId, id);
    String p = Text.requirePhone("phone", r.phone());
    String e = Text.email(Text.blankToNull(r.email()));
    String name = Text.name(r.fullName());
    // whoever cannot see the contact details sends none back: the stored ones must survive the save
    if (!online.aztrip.security.CurrentUser.has("customers.contact")) {
      var stored = jdbc.sql("SELECT phone, email FROM customers WHERE id = :id AND company_id = :c").param("id", id).param("c", companyId)
          .query((rs, n) -> new String[] {rs.getString(1), rs.getString(2)}).single();
      p = stored[0];
      e = stored[1];
    }
    if (p == null && e == null) throw ApiException.invalid("phone", "CONTACT_REQUIRED", "Telefon və ya e-poçt göstərilməlidir");
    if (!force) rejectDuplicate(companyId, p, e, id);
    checkAssignee(companyId, r.assignedMemberId());
    String source = r.source() == null ? null : r.source();
    if (source != null && !SOURCES.contains(source)) throw ApiException.invalid("source", "INVALID_SOURCE", "Mənbə yanlışdır");
    jdbc.sql("UPDATE customers SET full_name = :n, phone = :p, email = :e, birth_date = :b, source = COALESCE(:s, source), assigned_member_id = :a, notes = :notes, search_text = :t, updated_at = now() WHERE id = :id AND company_id = :c")
        .param("n", name).param("p", p).param("e", e).param("b", Text.requireBirthDate("birthDate", r.birthDate(), 18)).param("s", source).param("a", r.assignedMemberId()).param("notes", Text.blankToNull(r.notes()))
        .param("t", searchText(name, p, e)).param("id", id).param("c", companyId).update();
    audit.log("customer.updated", "CUSTOMER", id, companyId, null);
    return overview(companyId, id);
  }

  @Transactional
  public void delete(UUID companyId, UUID id) {
    int active = jdbc.sql("SELECT count(*) FROM bookings WHERE customer_id = :id AND company_id = :c AND status IN ('NEW','PENDING_CONFIRMATION','CONFIRMED','IN_PROGRESS')").param("id", id).param("c", companyId).query(Integer.class).single();
    if (active > 0) throw ApiException.conflict("ACTIVE_BOOKINGS", "Aktiv rezervasiyası olan müştəri silinə bilməz");
    int n = jdbc.sql("UPDATE customers SET deleted_at = now() WHERE id = :id AND company_id = :c AND deleted_at IS NULL").param("id", id).param("c", companyId).update();
    if (n == 0) throw ApiException.notFound("CUSTOMER_NOT_FOUND", "Müştəri tapılmadı");
    audit.log("customer.deleted", "CUSTOMER", id, companyId, null);
  }

  @Transactional(readOnly = true)
  public PageResponse<CustomerRow> list(UUID companyId, String q, String source, UUID assignee, Paging paging, String sort) {
    SqlQuery query = new SqlQuery(
        "c.id, c.full_name, c.phone, c.email, c.source, c.assigned_member_id, au.full_name AS assigned_name, c.created_at, (SELECT count(*) FROM bookings b WHERE b.customer_id = c.id) AS bookings",
        "customers c LEFT JOIN company_members am ON am.id = c.assigned_member_id LEFT JOIN users au ON au.id = am.user_id")
        .where("c.company_id = :c", "c", companyId).where("c.deleted_at IS NULL");
    if (q != null && !q.isBlank()) query.where("c.search_text LIKE :q", "q", "%" + Text.fold(q.trim()) + "%");
    query.whereIf(source, "c.source = :src", "src");
    query.whereIf(assignee, "c.assigned_member_id = :as", "as");
    String order = Sorts.order(sort, Map.of("name", "c.full_name", "createdAt", "c.created_at", "bookings", "bookings"), "c.created_at DESC", "c.id");
    return query.page(jdbc, paging, order, (rs, n) -> new CustomerRow(rs.getObject("id", UUID.class), rs.getString("full_name"), contact(rs.getString("phone")), contact(rs.getString("email")), rs.getString("source"),
        rs.getObject("assigned_member_id", UUID.class), rs.getString("assigned_name"), rs.getLong("bookings"), rs.getTimestamp("created_at").toInstant()));
  }

  @Transactional(readOnly = true)
  public CustomerOverview overview(UUID companyId, UUID id) {
    var c = jdbc.sql("SELECT c.*, au.full_name AS assigned_name FROM customers c LEFT JOIN company_members am ON am.id = c.assigned_member_id LEFT JOIN users au ON au.id = am.user_id WHERE c.id = :id AND c.company_id = :co AND c.deleted_at IS NULL")
        .param("id", id).param("co", companyId).query((rs, n) -> new Object[] {rs.getString("full_name"), rs.getString("phone"), rs.getString("email"), rs.getObject("birth_date", LocalDate.class), rs.getString("source"),
            rs.getObject("assigned_member_id", UUID.class), rs.getString("assigned_name"), rs.getString("notes"), rs.getObject("user_id") != null, rs.getTimestamp("created_at").toInstant()}).optional()
        .orElseThrow(() -> ApiException.notFound("CUSTOMER_NOT_FOUND", "Müştəri tapılmadı"));
    List<Money> billed = new ArrayList<>(), paid = new ArrayList<>(), outstanding = new ArrayList<>();
    jdbc.sql("SELECT currency, sum(total) AS billed, sum(paid_amount - refunded_amount) AS paid FROM bookings WHERE customer_id = :id AND company_id = :c AND status NOT IN ('CANCELLED','REJECTED','EXPIRED') GROUP BY currency")
        .param("id", id).param("c", companyId).query((rs, n) -> {
          BigDecimal b = rs.getBigDecimal("billed"), p = rs.getBigDecimal("paid");
          billed.add(new Money(rs.getString(1), b)); paid.add(new Money(rs.getString(1), p)); outstanding.add(new Money(rs.getString(1), b.subtract(p).max(BigDecimal.ZERO)));
          return 0;
        }).list();
    long bookings = jdbc.sql("SELECT count(*) FROM bookings WHERE customer_id = :id AND company_id = :c").param("id", id).param("c", companyId).query(Long.class).single();
    long leads = jdbc.sql("SELECT count(*) FROM leads WHERE customer_id = :id AND company_id = :c").param("id", id).param("c", companyId).query(Long.class).single();
    return new CustomerOverview(id, (String) c[0], contact((String) c[1]), contact((String) c[2]), (LocalDate) c[3], (String) c[4], (UUID) c[5], (String) c[6], (String) c[7], (boolean) c[8], (Instant) c[9], billed, paid, outstanding, bookings, leads);
  }

  @Transactional(readOnly = true)
  public List<CustomerBooking> bookings(UUID companyId, UUID id) {
    return jdbc.sql("SELECT id, code, service_title, status, payment_status, currency, total, paid_amount, service_date, created_at FROM bookings WHERE customer_id = :id AND company_id = :c ORDER BY created_at DESC LIMIT 100")
        .param("id", id).param("c", companyId).query((rs, n) -> new CustomerBooking(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6), rs.getBigDecimal(7),
            rs.getBigDecimal(8), rs.getObject(9, LocalDate.class), rs.getTimestamp(10).toInstant())).list();
  }

  @Transactional(readOnly = true)
  public List<CustomerLead> leads(UUID companyId, UUID id) {
    return jdbc.sql("SELECT id, title, status, amount, currency, created_at FROM leads WHERE customer_id = :id AND company_id = :c ORDER BY created_at DESC LIMIT 100")
        .param("id", id).param("c", companyId).query((rs, n) -> new CustomerLead(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getBigDecimal(4), rs.getString(5), rs.getTimestamp(6).toInstant())).list();
  }

  /** A customer's phone or e-mail, for those allowed to see it. */
  private static String contact(String value) {
    return online.aztrip.security.CurrentUser.has("customers.contact") ? value : null;
  }

  /** CSV with spreadsheet-injection protection: cells starting with = + - @ are prefixed. */
  @Transactional
  public String exportCsv(UUID companyId) {
    StringBuilder sb = new StringBuilder("﻿Ad,Telefon,E-poçt,Mənbə,Rezervasiya sayı,Yaradılıb\n");
    jdbc.sql("SELECT c.full_name, c.phone, c.email, c.source, c.created_at, (SELECT count(*) FROM bookings b WHERE b.customer_id = c.id) AS n FROM customers c WHERE c.company_id = :c AND c.deleted_at IS NULL ORDER BY c.created_at DESC LIMIT 50000")
        .param("c", companyId).query((rs, i) -> {
          sb.append(csv(rs.getString(1))).append(',').append(csv(contact(rs.getString(2)))).append(',').append(csv(contact(rs.getString(3)))).append(',').append(csv(rs.getString(4))).append(',').append(rs.getLong(6)).append(',')
              .append(rs.getTimestamp(5).toInstant()).append('\n');
          return 0;
        }).list();
    audit.log("customer.exported", "CUSTOMER", null, companyId, null);
    return sb.toString();
  }

  public static String csv(String v) {
    if (v == null) return "";
    String s = v;
    if (!s.isEmpty() && "=+-@\t\r".indexOf(s.charAt(0)) >= 0) s = "'" + s;
    return "\"" + s.replace("\"", "\"\"") + "\"";
  }
}
