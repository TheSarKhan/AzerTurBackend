package online.aztrip.finance;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.*;
import lombok.RequiredArgsConstructor;
import online.aztrip.audit.AuditService;
import online.aztrip.common.*;
import online.aztrip.crm.CustomerService;
import online.aztrip.finance.FinanceDtos.*;
import online.aztrip.security.CurrentUser;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class FinanceService {
  private final JdbcClient jdbc;
  private final AuditService audit;

  static final Set<String> EXPENSE_CATEGORIES = Set.of("HOTEL", "FLIGHT", "TRANSFER", "GUIDE", "VISA_INSURANCE", "ADVERTISING", "SALARY", "RENT", "OTHER");

  private static Instant start(LocalDate d) {
    return d.atStartOfDay().toInstant(ZoneOffset.UTC);
  }

  private Map<String, BigDecimal> money(String sql, Map<String, Object> params) {
    Map<String, BigDecimal> m = new TreeMap<>();
    var spec = jdbc.sql(sql);
    for (var e : params.entrySet()) spec = spec.param(e.getKey(), e.getValue());
    spec.query((rs, n) -> { m.put(rs.getString(1), rs.getBigDecimal(2)); return 0; }).list();
    return m;
  }

  // ---------------- summary ----------------
  @Transactional(readOnly = true)
  public Summary summary(UUID companyId, LocalDate from, LocalDate to) {
    if (from == null) from = LocalDate.now().withDayOfMonth(1);
    if (to == null) to = LocalDate.now();
    if (to.isBefore(from)) throw ApiException.invalid("to", "INVALID_RANGE", "Bitmə tarixi başlanğıcdan əvvəl ola bilməz");
    Map<String, Object> p = Map.of("c", companyId, "from", java.sql.Timestamp.from(start(from)), "to", java.sql.Timestamp.from(start(to.plusDays(1))), "fromD", from, "toD", to);
    Map<String, BigDecimal> revenue = money("SELECT currency, sum(amount) FROM payments WHERE company_id = :c AND voided_at IS NULL AND paid_at >= :from AND paid_at < :to GROUP BY currency", p);
    Map<String, BigDecimal> refunds = money("SELECT currency, sum(amount) FROM refunds WHERE company_id = :c AND status = 'COMPLETED' AND refunded_at >= :from AND refunded_at < :to GROUP BY currency", p);
    Map<String, BigDecimal> expenses = money("SELECT currency, sum(amount) FROM expenses WHERE company_id = :c AND deleted_at IS NULL AND incurred_on BETWEEN :fromD AND :toD GROUP BY currency", p);
    Map<String, BigDecimal> receivables = money("SELECT currency, sum(total - (paid_amount - refunded_amount)) FROM bookings WHERE company_id = :c AND status IN ('NEW','PENDING_CONFIRMATION','CONFIRMED','IN_PROGRESS','COMPLETED') AND total > paid_amount - refunded_amount GROUP BY currency", p);
    Map<String, BigDecimal> due = money("SELECT currency, sum(amount - paid_amount) FROM commission_records WHERE company_id = :c AND status IN ('ACCRUED','PARTIALLY_PAID','OVERDUE') GROUP BY currency", p);
    Map<String, BigDecimal> pending = money("SELECT currency, sum(amount) FROM commission_records WHERE company_id = :c AND status = 'PENDING' GROUP BY currency", p);
    Set<String> currencies = new TreeSet<>();
    for (Map<String, BigDecimal> m : List.of(revenue, refunds, expenses, receivables, due, pending)) currencies.addAll(m.keySet());
    List<CurrencySummary> out = new ArrayList<>();
    for (String cur : currencies) {
      BigDecimal r = revenue.getOrDefault(cur, BigDecimal.ZERO), rf = refunds.getOrDefault(cur, BigDecimal.ZERO), ex = expenses.getOrDefault(cur, BigDecimal.ZERO);
      out.add(new CurrencySummary(cur, r, rf, ex, r.subtract(rf).subtract(ex), receivables.getOrDefault(cur, BigDecimal.ZERO), due.getOrDefault(cur, BigDecimal.ZERO), pending.getOrDefault(cur, BigDecimal.ZERO)));
    }
    return new Summary(from, to, out);
  }

  // ---------------- expenses ----------------
  private void validateExpense(UUID companyId, ExpenseRequest r) {
    if (!EXPENSE_CATEGORIES.contains(r.category())) throw ApiException.invalid("category", "INVALID_CATEGORY", "Xərc kateqoriyası yanlışdır");
    if (jdbc.sql("SELECT 1 FROM currencies WHERE code = :c AND active").param("c", r.currency()).query(Integer.class).optional().isEmpty()) throw ApiException.invalid("currency", "INVALID_CURRENCY", "Valyuta yanlışdır");
    if (r.incurredOn().isAfter(LocalDate.now().plusDays(1))) throw ApiException.invalid("incurredOn", "FUTURE_DATE", "Tarix gələcəkdə ola bilməz");
    if (r.bookingId() != null && jdbc.sql("SELECT 1 FROM bookings WHERE id = :b AND company_id = :c").param("b", r.bookingId()).param("c", companyId).query(Integer.class).optional().isEmpty())
      throw ApiException.invalid("bookingId", "BOOKING_NOT_FOUND", "Rezervasiya tapılmadı");
  }

  @Transactional
  public ExpenseView createExpense(UUID companyId, ExpenseRequest r) {
    validateExpense(companyId, r);
    UUID id = Ids.next();
    jdbc.sql("INSERT INTO expenses (id, company_id, category, amount, currency, incurred_on, vendor, description, booking_id, recorded_by) VALUES (:id, :c, :cat, :a, :cur, :d, :v, :ds, :b, :u)")
        .param("id", id).param("c", companyId).param("cat", r.category()).param("a", r.amount()).param("cur", r.currency()).param("d", r.incurredOn()).param("v", Text.blankToNull(r.vendor()))
        .param("ds", Text.blankToNull(r.description())).param("b", r.bookingId()).param("u", CurrentUser.userId()).update();
    audit.log("expense.created", "EXPENSE", id, companyId, r.amount() + " " + r.currency());
    return expense(companyId, id);
  }

  @Transactional
  public ExpenseView updateExpense(UUID companyId, UUID id, ExpenseRequest r) {
    validateExpense(companyId, r);
    int n = jdbc.sql("UPDATE expenses SET category = :cat, amount = :a, currency = :cur, incurred_on = :d, vendor = :v, description = :ds, booking_id = :b WHERE id = :id AND company_id = :c AND deleted_at IS NULL")
        .param("cat", r.category()).param("a", r.amount()).param("cur", r.currency()).param("d", r.incurredOn()).param("v", Text.blankToNull(r.vendor())).param("ds", Text.blankToNull(r.description()))
        .param("b", r.bookingId()).param("id", id).param("c", companyId).update();
    if (n == 0) throw ApiException.notFound("EXPENSE_NOT_FOUND", "Xərc tapılmadı");
    audit.log("expense.updated", "EXPENSE", id, companyId, null);
    return expense(companyId, id);
  }

  @Transactional
  public void deleteExpense(UUID companyId, UUID id) {
    int n = jdbc.sql("UPDATE expenses SET deleted_at = now() WHERE id = :id AND company_id = :c AND deleted_at IS NULL").param("id", id).param("c", companyId).update();
    if (n == 0) throw ApiException.notFound("EXPENSE_NOT_FOUND", "Xərc tapılmadı");
    audit.log("expense.deleted", "EXPENSE", id, companyId, null);
  }

  private static final RowMapper<ExpenseView> EXPENSE = (rs, n) -> new ExpenseView(rs.getObject("id", UUID.class), rs.getString("category"), rs.getBigDecimal("amount"), rs.getString("currency"), rs.getObject("incurred_on", LocalDate.class),
      rs.getString("vendor"), rs.getString("description"), rs.getObject("booking_id", UUID.class), rs.getString("code"), rs.getTimestamp("created_at").toInstant());

  @Transactional(readOnly = true)
  public ExpenseView expense(UUID companyId, UUID id) {
    return jdbc.sql("SELECT e.*, b.code FROM expenses e LEFT JOIN bookings b ON b.id = e.booking_id WHERE e.id = :id AND e.company_id = :c AND e.deleted_at IS NULL").param("id", id).param("c", companyId).query(EXPENSE).optional()
        .orElseThrow(() -> ApiException.notFound("EXPENSE_NOT_FOUND", "Xərc tapılmadı"));
  }

  private SqlQuery expenseQuery(UUID companyId, String category, LocalDate from, LocalDate to, UUID bookingId, String q) {
    SqlQuery query = new SqlQuery("e.*, b.code", "expenses e LEFT JOIN bookings b ON b.id = e.booking_id").where("e.company_id = :c", "c", companyId).where("e.deleted_at IS NULL");
    query.whereIf(category, "e.category = :cat", "cat");
    query.whereIf(bookingId, "e.booking_id = :b", "b");
    if (from != null) query.where("e.incurred_on >= :f", "f", from);
    if (to != null) query.where("e.incurred_on <= :t", "t", to);
    if (q != null && !q.isBlank()) query.where("(lower(e.vendor) LIKE :q OR lower(e.description) LIKE :q)", "q", "%" + q.trim().toLowerCase() + "%");
    return query;
  }

  @Transactional(readOnly = true)
  public PageResponse<ExpenseView> expenses(UUID companyId, String category, LocalDate from, LocalDate to, UUID bookingId, String q, Paging paging, String sort) {
    String order = Sorts.order(sort, Map.of("date", "e.incurred_on", "amount", "e.amount", "category", "e.category"), "e.incurred_on DESC", "e.id");
    return expenseQuery(companyId, category, from, to, bookingId, q).page(jdbc, paging, order, EXPENSE);
  }

  @Transactional
  public String exportExpenses(UUID companyId, String category, LocalDate from, LocalDate to) {
    StringBuilder sb = new StringBuilder("﻿Tarix,Kateqoriya,Məbləğ,Valyuta,Təchizatçı,Təsvir,Rezervasiya\n");
    for (ExpenseView e : expenseQuery(companyId, category, from, to, null, null).list(jdbc, "e.incurred_on DESC", 50000, EXPENSE))
      sb.append(e.incurredOn()).append(',').append(e.category()).append(',').append(e.amount()).append(',').append(e.currency()).append(',').append(CustomerService.csv(e.vendor())).append(',')
          .append(CustomerService.csv(e.description())).append(',').append(CustomerService.csv(e.bookingCode())).append('\n');
    audit.log("finance.exported", "EXPENSE", null, companyId, null);
    return sb.toString();
  }

  // ---------------- payments ----------------
  @Transactional(readOnly = true)
  public PageResponse<PaymentRow> payments(UUID companyId, String method, LocalDate from, LocalDate to, String q, Boolean includeVoided, Paging paging) {
    SqlQuery query = new SqlQuery("p.id, p.booking_id, b.code, cu.full_name AS customer, p.amount, p.currency, p.method, p.paid_at, p.reference, p.voided_at IS NOT NULL AS voided",
        "payments p JOIN bookings b ON b.id = p.booking_id JOIN customers cu ON cu.id = b.customer_id").where("p.company_id = :c", "c", companyId);
    if (!Boolean.TRUE.equals(includeVoided)) query.where("p.voided_at IS NULL");
    query.whereIf(method, "p.method = :m", "m");
    if (from != null) query.where("p.paid_at >= :f", "f", java.sql.Timestamp.from(start(from)));
    if (to != null) query.where("p.paid_at < :t", "t", java.sql.Timestamp.from(start(to.plusDays(1))));
    if (q != null && !q.isBlank()) query.where("(lower(b.code) LIKE :q OR lower(cu.full_name) LIKE :q OR lower(p.reference) LIKE :q)", "q", "%" + q.trim().toLowerCase() + "%");
    return query.page(jdbc, paging, "p.paid_at DESC, p.id", (rs, n) -> new PaymentRow(rs.getObject("id", UUID.class), rs.getObject("booking_id", UUID.class), rs.getString("code"), rs.getString("customer"), rs.getBigDecimal("amount"),
        rs.getString("currency"), rs.getString("method"), rs.getTimestamp("paid_at").toInstant(), rs.getString("reference"), rs.getBoolean("voided")));
  }

  // ---------------- commissions as seen by the company ----------------
  @Transactional(readOnly = true)
  public PageResponse<CommissionRow> commissions(UUID companyId, String status, Paging paging) {
    SqlQuery q = new SqlQuery("r.id, r.booking_id, b.code, b.service_title, r.currency, r.base_amount, r.percent, r.amount, r.paid_amount, r.status, r.accrued_at, r.settlement_id, r.dispute_note",
        "commission_records r JOIN bookings b ON b.id = r.booking_id").where("r.company_id = :c", "c", companyId);
    q.whereIf(status, "r.status = :s", "s");
    return q.page(jdbc, paging, "r.created_at DESC, r.id", (rs, n) -> new CommissionRow(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4), rs.getString(5), rs.getBigDecimal(6), rs.getBigDecimal(7),
        rs.getBigDecimal(8), rs.getBigDecimal(9), rs.getString(10), rs.getTimestamp(11) == null ? null : rs.getTimestamp(11).toInstant(), rs.getObject(12, UUID.class), rs.getString(13)));
  }

  @Transactional(readOnly = true)
  public PageResponse<SettlementRow> settlements(UUID companyId, Paging paging) {
    SqlQuery q = new SqlQuery("s.id, s.code, s.currency, s.period_start, s.period_end, s.total, s.paid, s.status, s.due_date, s.issued_at", "settlements s")
        .where("s.company_id = :c", "c", companyId).where("s.status <> 'DRAFT'");
    return q.page(jdbc, paging, "s.period_end DESC, s.id", (rs, n) -> new SettlementRow(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getObject(4, LocalDate.class), rs.getObject(5, LocalDate.class), rs.getBigDecimal(6),
        rs.getBigDecimal(7), rs.getString(8), rs.getObject(9, LocalDate.class), rs.getTimestamp(10) == null ? null : rs.getTimestamp(10).toInstant()));
  }

  @Transactional
  public void dispute(UUID companyId, UUID commissionId, String note) {
    int n = jdbc.sql("UPDATE commission_records SET status = 'DISPUTED', dispute_note = :n, updated_at = now() WHERE id = :id AND company_id = :c AND status IN ('ACCRUED','OVERDUE','PARTIALLY_PAID')").param("n", note).param("id", commissionId).param("c", companyId).update();
    if (n == 0) throw ApiException.conflict("CANNOT_DISPUTE", "Bu komissiya qeydi mübahisələndirilə bilməz");
    audit.log("commission.disputed", "COMMISSION", commissionId, companyId, note);
  }
}
