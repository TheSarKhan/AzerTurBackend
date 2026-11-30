package online.aztrip.booking;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import online.aztrip.audit.AuditService;
import online.aztrip.common.Ids;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Commission: the percentage is frozen on the booking when it is created. Priority of rules:
 * company+category, company, category, platform default. Companies pay nothing on their own channels.
 */
@Service
@RequiredArgsConstructor
public class CommissionService {
  private final JdbcClient jdbc;
  private final AuditService audit;

  public static final Set<String> COMMISSIONABLE_SOURCES = Set.of("MARKETPLACE", "TRAVEL_REQUEST");

  public BigDecimal resolvePercent(UUID companyId, UUID categoryId, String source) {
    if (!COMMISSIONABLE_SOURCES.contains(source)) return BigDecimal.ZERO;
    BigDecimal rule = jdbc.sql(
            """
            SELECT percent FROM commission_rules
            WHERE active AND (company_id = :c OR company_id IS NULL) AND (category_id = :cat OR category_id IS NULL)
              AND (company_id IS NOT NULL OR category_id IS NOT NULL)
              AND (valid_from IS NULL OR valid_from <= current_date) AND (valid_to IS NULL OR valid_to >= current_date)
            ORDER BY (CASE WHEN company_id IS NOT NULL THEN 2 ELSE 0 END + CASE WHEN category_id IS NOT NULL THEN 1 ELSE 0 END) DESC, created_at DESC
            LIMIT 1
            """)
        .param("c", companyId).param("cat", categoryId).query(BigDecimal.class).optional().orElse(null);
    if (rule != null) return rule;
    String def = jdbc.sql("SELECT value FROM system_config WHERE key = 'commission.default_percent'").query(String.class).optional().orElse("15");
    return new BigDecimal(def);
  }

  public static BigDecimal amount(BigDecimal base, BigDecimal percent) {
    return base.multiply(percent).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
  }

  /** Creates the pending record for a commissionable booking. */
  public void open(UUID bookingId, UUID companyId, String currency, BigDecimal total, BigDecimal percent) {
    if (percent.signum() <= 0) return;
    jdbc.sql("INSERT INTO commission_records (id, company_id, booking_id, currency, base_amount, percent, amount, status) VALUES (:id, :c, :b, :cur, :base, :p, :a, 'PENDING')")
        .param("id", Ids.next()).param("c", companyId).param("b", bookingId).param("cur", currency).param("base", total).param("p", percent).param("a", amount(total, percent)).update();
  }

  /** The service was delivered: commission becomes payable. Base is what the customer finally paid for. */
  public void accrue(UUID bookingId) {
    jdbc.sql(
            """
            UPDATE commission_records r SET status = 'ACCRUED', accrued_at = now(), updated_at = now(),
              base_amount = GREATEST(b.total - b.refunded_amount, 0), amount = ROUND(GREATEST(b.total - b.refunded_amount, 0) * r.percent / 100, 2)
            FROM bookings b WHERE r.booking_id = b.id AND r.booking_id = :b AND r.status = 'PENDING'
            """)
        .param("b", bookingId).update();
  }

  /** Booking cancelled/rejected/expired: nothing is owed. Settled records are kept and flagged for the admin. */
  public void reverse(UUID bookingId, String why) {
    int n = jdbc.sql("UPDATE commission_records SET status = 'REVERSED', updated_at = now() WHERE booking_id = :b AND status IN ('PENDING','ACCRUED','OVERDUE') AND settlement_id IS NULL").param("b", bookingId).update();
    if (n > 0) audit.log("commission.reversed", "BOOKING", bookingId, null, why);
  }

  /** A refund after completion lowers the commission base; every change leaves an audit entry. */
  public void adjustForRefund(UUID bookingId, BigDecimal totalRefunded) {
    var row = jdbc.sql("SELECT r.id, r.status, r.amount, b.total, r.percent FROM commission_records r JOIN bookings b ON b.id = r.booking_id WHERE r.booking_id = :b")
        .param("b", bookingId).query((rs, n) -> new Object[] {rs.getObject(1, UUID.class), rs.getString(2), rs.getBigDecimal(3), rs.getBigDecimal(4), rs.getBigDecimal(5)}).optional().orElse(null);
    if (row == null || "REVERSED".equals(row[1]) || "PAID".equals(row[1])) return;
    BigDecimal base = ((BigDecimal) row[3]).subtract(totalRefunded).max(BigDecimal.ZERO);
    BigDecimal newAmount = amount(base, (BigDecimal) row[4]);
    jdbc.sql("UPDATE commission_records SET base_amount = :base, amount = :a, updated_at = now() WHERE id = :id").param("base", base).param("a", newAmount).param("id", row[0]).update();
    audit.log("commission.adjusted", "BOOKING", bookingId, null, row[2] + " -> " + newAmount);
  }
}
