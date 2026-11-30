package online.aztrip.settlement;

import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.*;
import lombok.RequiredArgsConstructor;
import online.aztrip.audit.AuditService;
import online.aztrip.booking.CommissionService;
import online.aztrip.common.*;
import online.aztrip.notification.NotificationService;
import online.aztrip.security.CurrentUser;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Commission rules, monthly settlements and their payments (admin side). */
@Service
@RequiredArgsConstructor
public class SettlementService {
  private final JdbcClient jdbc;
  private final AuditService audit;
  private final NotificationService notifications;
  private final CommissionService commission;

  public record RuleRequest(UUID companyId, UUID categoryId, @NotNull @DecimalMin("0") @DecimalMax("100") BigDecimal percent, Boolean active, LocalDate validFrom, LocalDate validTo, @Size(max = 300) String note) {}
  public record RuleView(UUID id, UUID companyId, String companyName, UUID categoryId, String categoryName, BigDecimal percent, boolean active, LocalDate validFrom, LocalDate validTo, String note, Instant createdAt) {}
  public record GenerateRequest(@NotNull LocalDate periodStart, @NotNull LocalDate periodEnd, UUID companyId) {}
  public record PaymentRequest(@NotNull @DecimalMin("0.01") BigDecimal amount, Instant paidAt, @Size(max = 120) String reference, @Size(max = 300) String note) {}
  public record ResolveRequest(@NotBlank String action, @DecimalMin("0") BigDecimal newAmount, @Size(max = 500) String note) {}
  public record SettlementRow(UUID id, String code, UUID companyId, String companyName, String currency, LocalDate periodStart, LocalDate periodEnd, BigDecimal total, BigDecimal paid, String status, LocalDate dueDate, Instant issuedAt, long items) {}
  public record ItemView(UUID commissionId, UUID bookingId, String bookingCode, String serviceTitle, BigDecimal baseAmount, BigDecimal percent, BigDecimal amount, BigDecimal paidAmount, String status) {}
  public record PaymentView(UUID id, BigDecimal amount, Instant paidAt, String reference, String note) {}
  public record SettlementDetail(SettlementRow settlement, List<ItemView> items, List<PaymentView> payments) {}
  public record CommissionAdminRow(UUID id, UUID companyId, String companyName, String bookingCode, String currency, BigDecimal baseAmount, BigDecimal percent, BigDecimal amount, BigDecimal paidAmount, String status, UUID settlementId, String disputeNote, Instant createdAt) {}
  public record Preview(BigDecimal percent, String basis) {}

  // ---------------- rules ----------------
  @Transactional(readOnly = true)
  public List<RuleView> rules() {
    return jdbc.sql("SELECT r.*, c.brand_name, sc.name_az FROM commission_rules r LEFT JOIN companies c ON c.id = r.company_id LEFT JOIN service_categories sc ON sc.id = r.category_id ORDER BY r.active DESC, r.created_at DESC")
        .query((rs, n) -> new RuleView(rs.getObject("id", UUID.class), rs.getObject("company_id", UUID.class), rs.getString("brand_name"), rs.getObject("category_id", UUID.class), rs.getString("name_az"), rs.getBigDecimal("percent"),
            rs.getBoolean("active"), rs.getObject("valid_from", LocalDate.class), rs.getObject("valid_to", LocalDate.class), rs.getString("note"), rs.getTimestamp("created_at").toInstant())).list();
  }

  @Transactional
  public RuleView saveRule(UUID id, RuleRequest r) {
    if (r.companyId() == null && r.categoryId() == null) throw ApiException.invalid("companyId", "SCOPE_REQUIRED", "Şirkət və ya kateqoriya göstərilməlidir; ümumi faiz Konfiqurasiyada dəyişdirilir");
    if (r.validFrom() != null && r.validTo() != null && r.validTo().isBefore(r.validFrom())) throw ApiException.invalid("validTo", "INVALID_RANGE", "Tarix aralığı yanlışdır");
    UUID rid = id == null ? Ids.next() : id;
    if (id == null)
      jdbc.sql("INSERT INTO commission_rules (id, company_id, category_id, percent, active, valid_from, valid_to, note, created_by) VALUES (:id, :c, :cat, :p, :a, :vf, :vt, :n, :u)")
          .param("id", rid).param("c", r.companyId()).param("cat", r.categoryId()).param("p", r.percent()).param("a", r.active() == null || r.active()).param("vf", r.validFrom()).param("vt", r.validTo()).param("n", Text.blankToNull(r.note())).param("u", CurrentUser.userId()).update();
    else if (jdbc.sql("UPDATE commission_rules SET company_id = :c, category_id = :cat, percent = :p, active = :a, valid_from = :vf, valid_to = :vt, note = :n WHERE id = :id").param("c", r.companyId()).param("cat", r.categoryId()).param("p", r.percent())
        .param("a", r.active() == null || r.active()).param("vf", r.validFrom()).param("vt", r.validTo()).param("n", Text.blankToNull(r.note())).param("id", rid).update() == 0)
      throw ApiException.notFound("RULE_NOT_FOUND", "Qayda tapılmadı");
    audit.log("commission.rule_saved", "COMMISSION_RULE", rid, r.companyId(), r.percent().toPlainString());
    return rules().stream().filter(x -> x.id().equals(rid)).findFirst().orElseThrow();
  }

  @Transactional
  public void deleteRule(UUID id) {
    jdbc.sql("DELETE FROM commission_rules WHERE id = :i").param("i", id).update();
    audit.log("commission.rule_deleted", "COMMISSION_RULE", id, null, null);
  }

  @Transactional(readOnly = true)
  public Preview preview(UUID companyId, UUID categoryId) {
    BigDecimal p = commission.resolvePercent(companyId, categoryId, "MARKETPLACE");
    return new Preview(p, "company+category > company > category > default");
  }

  // ---------------- records ----------------
  @Transactional(readOnly = true)
  public PageResponse<CommissionAdminRow> records(String status, UUID companyId, LocalDate from, LocalDate to, Paging paging) {
    SqlQuery q = new SqlQuery("r.id, r.company_id, c.brand_name, b.code, r.currency, r.base_amount, r.percent, r.amount, r.paid_amount, r.status, r.settlement_id, r.dispute_note, r.created_at",
        "commission_records r JOIN companies c ON c.id = r.company_id JOIN bookings b ON b.id = r.booking_id");
    q.whereIf(status, "r.status = :s", "s");
    q.whereIf(companyId, "r.company_id = :c", "c");
    if (from != null) q.where("r.created_at >= :f", "f", java.sql.Timestamp.from(from.atStartOfDay().toInstant(ZoneOffset.UTC)));
    if (to != null) q.where("r.created_at < :t", "t", java.sql.Timestamp.from(to.plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC)));
    return q.page(jdbc, paging, "r.created_at DESC, r.id", (rs, n) -> new CommissionAdminRow(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4), rs.getString(5), rs.getBigDecimal(6), rs.getBigDecimal(7),
        rs.getBigDecimal(8), rs.getBigDecimal(9), rs.getString(10), rs.getObject(11, UUID.class), rs.getString(12), rs.getTimestamp(13).toInstant()));
  }

  /** Admin decision on a company's dispute: keep it, correct the amount, or cancel the commission. */
  @Transactional
  public void resolveDispute(UUID commissionId, ResolveRequest r) {
    var rec = jdbc.sql("SELECT status, settlement_id, paid_amount, amount FROM commission_records WHERE id = :i FOR UPDATE").param("i", commissionId).query((rs, n) -> new Object[] {rs.getString(1), rs.getObject(2, UUID.class), rs.getBigDecimal(3), rs.getBigDecimal(4)}).optional()
        .orElseThrow(() -> ApiException.notFound("COMMISSION_NOT_FOUND", "Komissiya qeydi tapılmadı"));
    if (!"DISPUTED".equals(rec[0])) throw ApiException.conflict("NOT_DISPUTED", "Qeyd mübahisədə deyil");
    BigDecimal paid = (BigDecimal) rec[2];
    switch (r.action()) {
      case "UPHOLD" -> jdbc.sql("UPDATE commission_records SET status = CASE WHEN paid_amount >= amount THEN 'PAID' WHEN paid_amount > 0 THEN 'PARTIALLY_PAID' ELSE 'ACCRUED' END, dispute_note = NULL, updated_at = now() WHERE id = :i").param("i", commissionId).update();
      case "ADJUST" -> {
        if (r.newAmount() == null || r.newAmount().compareTo(paid) < 0) throw ApiException.invalid("newAmount", "INVALID_AMOUNT", "Yeni məbləğ artıq ödənilmiş məbləğdən az ola bilməz");
        jdbc.sql("UPDATE commission_records SET amount = :a, status = CASE WHEN paid_amount >= :a THEN 'PAID' WHEN paid_amount > 0 THEN 'PARTIALLY_PAID' ELSE 'ACCRUED' END, dispute_note = NULL, updated_at = now() WHERE id = :i").param("a", r.newAmount()).param("i", commissionId).update();
      }
      case "REVERSE" -> {
        if (paid.signum() > 0) throw ApiException.conflict("ALREADY_PAID", "Ödənilmiş komissiya ləğv edilə bilməz, düzəliş edin");
        jdbc.sql("UPDATE commission_records SET status = 'REVERSED', updated_at = now() WHERE id = :i").param("i", commissionId).update();
      }
      default -> throw ApiException.invalid("action", "INVALID_ACTION", "Əməliyyat yanlışdır");
    }
    if (rec[1] != null) recomputeSettlement((UUID) rec[1]);
    audit.log("commission.dispute_resolved", "COMMISSION", commissionId, null, r.action() + (r.note() == null ? "" : ": " + r.note()));
  }

  // ---------------- settlements ----------------
  private static final String S_SELECT = "s.id, s.code, s.company_id, c.brand_name, s.currency, s.period_start, s.period_end, s.total, s.paid, s.status, s.due_date, s.issued_at, (SELECT count(*) FROM commission_records r WHERE r.settlement_id = s.id) AS items";
  private static final String S_FROM = "settlements s JOIN companies c ON c.id = s.company_id";
  private static final RowMapper<SettlementRow> S_ROW = (rs, n) -> new SettlementRow(rs.getObject("id", UUID.class), rs.getString("code"), rs.getObject("company_id", UUID.class), rs.getString("brand_name"), rs.getString("currency"),
      rs.getObject("period_start", LocalDate.class), rs.getObject("period_end", LocalDate.class), rs.getBigDecimal("total"), rs.getBigDecimal("paid"), rs.getString("status"), rs.getObject("due_date", LocalDate.class),
      rs.getTimestamp("issued_at") == null ? null : rs.getTimestamp("issued_at").toInstant(), rs.getLong("items"));

  /** Collects every accrued, not yet settled commission of the period into one draft per company and currency. */
  @Transactional
  public List<SettlementRow> generate(GenerateRequest r) {
    if (r.periodEnd().isBefore(r.periodStart())) throw ApiException.invalid("periodEnd", "INVALID_RANGE", "Dövr yanlışdır");
    var to = java.sql.Timestamp.from(r.periodEnd().plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC));
    var from = java.sql.Timestamp.from(r.periodStart().atStartOfDay().toInstant(ZoneOffset.UTC));
    List<Object[]> groups = jdbc.sql(
            """
            SELECT company_id, currency FROM commission_records
            WHERE status = 'ACCRUED' AND settlement_id IS NULL AND accrued_at >= :f AND accrued_at < :t AND (CAST(:c AS uuid) IS NULL OR company_id = CAST(:c AS uuid))
            GROUP BY company_id, currency
            """)
        .param("f", from).param("t", to).param("c", r.companyId()).query((rs, n) -> new Object[] {rs.getObject(1, UUID.class), rs.getString(2)}).list();
    List<UUID> created = new ArrayList<>();
    for (Object[] g : groups) {
      UUID id = Ids.next();
      String code = jdbc.sql("SELECT 'STL-' || to_char(now(), 'YYYY') || '-' || nextval('settlement_code_seq')").query(String.class).single();
      jdbc.sql("INSERT INTO settlements (id, code, company_id, currency, period_start, period_end, created_by) VALUES (:id, :code, :c, :cur, :ps, :pe, :u)")
          .param("id", id).param("code", code).param("c", g[0]).param("cur", g[1]).param("ps", r.periodStart()).param("pe", r.periodEnd()).param("u", CurrentUser.userId()).update();
      jdbc.sql("UPDATE commission_records SET settlement_id = :s, updated_at = now() WHERE company_id = :c AND currency = :cur AND status = 'ACCRUED' AND settlement_id IS NULL AND accrued_at >= :f AND accrued_at < :t")
          .param("s", id).param("c", g[0]).param("cur", g[1]).param("f", from).param("t", to).update();
      recomputeSettlement(id);
      created.add(id);
      audit.log("settlement.generated", "SETTLEMENT", id, (UUID) g[0], code);
    }
    return created.stream().map(this::row).toList();
  }

  private void recomputeSettlement(UUID id) {
    jdbc.sql("UPDATE settlements s SET total = COALESCE((SELECT sum(amount) FROM commission_records r WHERE r.settlement_id = s.id AND r.status <> 'REVERSED'), 0), updated_at = now() WHERE s.id = :i").param("i", id).update();
  }

  private SettlementRow row(UUID id) {
    return jdbc.sql("SELECT " + S_SELECT + " FROM " + S_FROM + " WHERE s.id = :i").param("i", id).query(S_ROW).optional().orElseThrow(() -> ApiException.notFound("SETTLEMENT_NOT_FOUND", "Hesablaşma tapılmadı"));
  }

  @Transactional(readOnly = true)
  public PageResponse<SettlementRow> list(String status, UUID companyId, Paging paging) {
    SqlQuery q = new SqlQuery(S_SELECT, S_FROM);
    q.whereIf(status, "s.status = :s", "s");
    q.whereIf(companyId, "s.company_id = :c", "c");
    return q.page(jdbc, paging, "s.created_at DESC, s.id", S_ROW);
  }

  @Transactional(readOnly = true)
  public SettlementDetail detail(UUID id) {
    SettlementRow s = row(id);
    List<ItemView> items = jdbc.sql("SELECT r.id, r.booking_id, b.code, b.service_title, r.base_amount, r.percent, r.amount, r.paid_amount, r.status FROM commission_records r JOIN bookings b ON b.id = r.booking_id WHERE r.settlement_id = :s ORDER BY r.accrued_at, r.id")
        .param("s", id).query((rs, n) -> new ItemView(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4), rs.getBigDecimal(5), rs.getBigDecimal(6), rs.getBigDecimal(7), rs.getBigDecimal(8), rs.getString(9))).list();
    List<PaymentView> payments = jdbc.sql("SELECT id, amount, paid_at, reference, note FROM settlement_payments WHERE settlement_id = :s ORDER BY paid_at").param("s", id)
        .query((rs, n) -> new PaymentView(rs.getObject(1, UUID.class), rs.getBigDecimal(2), rs.getTimestamp(3).toInstant(), rs.getString(4), rs.getString(5))).list();
    return new SettlementDetail(s, items, payments);
  }

  @Transactional
  public SettlementRow issue(UUID id) {
    var s = jdbc.sql("SELECT status, company_id, code, total FROM settlements WHERE id = :i FOR UPDATE").param("i", id).query((rs, n) -> new Object[] {rs.getString(1), rs.getObject(2, UUID.class), rs.getString(3), rs.getBigDecimal(4)}).optional()
        .orElseThrow(() -> ApiException.notFound("SETTLEMENT_NOT_FOUND", "Hesablaşma tapılmadı"));
    if (!"DRAFT".equals(s[0])) throw ApiException.conflict("INVALID_STATUS", "Yalnız qaralama təqdim edilə bilər");
    if (((BigDecimal) s[3]).signum() <= 0) throw ApiException.conflict("EMPTY_SETTLEMENT", "Boş hesablaşma təqdim edilə bilməz");
    int days = Integer.parseInt(jdbc.sql("SELECT value FROM system_config WHERE key = 'commission.settlement_due_days'").query(String.class).optional().orElse("10"));
    jdbc.sql("UPDATE settlements SET status = 'ISSUED', issued_at = now(), due_date = current_date + :d, updated_at = now() WHERE id = :i").param("d", days).param("i", id).update();
    notifications.toCompanyWithEmail((UUID) s[1], "finance.view", "settlement.issued", "Yeni komissiya hesablaşması", s[2] + " — " + s[3], "/finance/settlements");
    audit.log("settlement.issued", "SETTLEMENT", id, (UUID) s[1], null);
    return row(id);
  }

  @Transactional
  public void cancel(UUID id) {
    var s = jdbc.sql("SELECT status FROM settlements WHERE id = :i FOR UPDATE").param("i", id).query(String.class).optional().orElseThrow(() -> ApiException.notFound("SETTLEMENT_NOT_FOUND", "Hesablaşma tapılmadı"));
    if (!"DRAFT".equals(s)) throw ApiException.conflict("INVALID_STATUS", "Yalnız qaralama ləğv edilə bilər");
    jdbc.sql("UPDATE commission_records SET settlement_id = NULL, updated_at = now() WHERE settlement_id = :i").param("i", id).update();
    jdbc.sql("DELETE FROM settlements WHERE id = :i").param("i", id).update();
    audit.log("settlement.cancelled", "SETTLEMENT", id, null, null);
  }

  /** Records a received payment and spreads it over the settlement's commissions, oldest first. */
  @Transactional
  public SettlementDetail pay(UUID id, PaymentRequest r) {
    var s = jdbc.sql("SELECT status, total, paid, company_id, code FROM settlements WHERE id = :i FOR UPDATE").param("i", id).query((rs, n) -> new Object[] {rs.getString(1), rs.getBigDecimal(2), rs.getBigDecimal(3), rs.getObject(4, UUID.class), rs.getString(5)}).optional()
        .orElseThrow(() -> ApiException.notFound("SETTLEMENT_NOT_FOUND", "Hesablaşma tapılmadı"));
    if (!Set.of("ISSUED", "PARTIALLY_PAID", "OVERDUE", "DISPUTED").contains(s[0])) throw ApiException.conflict("INVALID_STATUS", "Bu statusda ödəniş qeyd olunmur");
    BigDecimal remaining = ((BigDecimal) s[1]).subtract((BigDecimal) s[2]);
    if (r.amount().compareTo(remaining) > 0) throw ApiException.invalid("amount", "OVERPAYMENT", "Məbləğ qalıq borcdan çoxdur (" + remaining + ")");
    jdbc.sql("INSERT INTO settlement_payments (id, settlement_id, amount, paid_at, reference, note, recorded_by) VALUES (:id, :s, :a, :p, :ref, :n, :u)")
        .param("id", Ids.next()).param("s", id).param("a", r.amount()).param("p", java.sql.Timestamp.from(r.paidAt() == null ? Instant.now() : r.paidAt())).param("ref", Text.blankToNull(r.reference())).param("n", Text.blankToNull(r.note())).param("u", CurrentUser.userId()).update();
    BigDecimal left = r.amount();
    var records = jdbc.sql("SELECT id, amount, paid_amount FROM commission_records WHERE settlement_id = :s AND status IN ('ACCRUED','PARTIALLY_PAID','OVERDUE') ORDER BY accrued_at, id FOR UPDATE").param("s", id)
        .query((rs, n) -> new Object[] {rs.getObject(1, UUID.class), rs.getBigDecimal(2), rs.getBigDecimal(3)}).list();
    for (Object[] rec : records) {
      if (left.signum() <= 0) break;
      BigDecimal due = ((BigDecimal) rec[1]).subtract((BigDecimal) rec[2]);
      BigDecimal apply = due.min(left);
      BigDecimal newPaid = ((BigDecimal) rec[2]).add(apply);
      jdbc.sql("UPDATE commission_records SET paid_amount = :p, status = CASE WHEN :p >= amount THEN 'PAID' ELSE 'PARTIALLY_PAID' END, updated_at = now() WHERE id = :i").param("p", newPaid).param("i", rec[0]).update();
      left = left.subtract(apply);
    }
    BigDecimal paid = ((BigDecimal) s[2]).add(r.amount());
    boolean full = paid.compareTo((BigDecimal) s[1]) >= 0;
    jdbc.sql("UPDATE settlements SET paid = :p, status = CASE WHEN :full THEN 'PAID' ELSE 'PARTIALLY_PAID' END, paid_at = CASE WHEN :full THEN now() ELSE paid_at END, updated_at = now() WHERE id = :i").param("p", paid).param("full", full).param("i", id).update();
    notifications.toCompany((UUID) s[3], "finance.view", "settlement.paid", full ? "Hesablaşma ödənildi" : "Hesablaşma üzrə ödəniş qəbul edildi", s[4] + " — " + r.amount(), "/finance/settlements");
    audit.log("settlement.payment", "SETTLEMENT", id, (UUID) s[3], r.amount().toPlainString());
    return detail(id);
  }

  /** Daily job: issued settlements past their due date become overdue, and so do their unpaid commissions. */
  @Transactional
  public int markOverdue() {
    int n = jdbc.sql("UPDATE settlements SET status = 'OVERDUE', updated_at = now() WHERE status IN ('ISSUED','PARTIALLY_PAID') AND due_date < current_date").update();
    if (n > 0) jdbc.sql("UPDATE commission_records SET status = 'OVERDUE', updated_at = now() WHERE status IN ('ACCRUED','PARTIALLY_PAID') AND settlement_id IN (SELECT id FROM settlements WHERE status = 'OVERDUE')").update();
    return n;
  }
}
