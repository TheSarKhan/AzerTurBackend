package online.aztrip.finance;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.*;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import online.aztrip.common.ApiException;
import online.aztrip.crm.CrmDtos.Money;
import online.aztrip.finance.FinanceDtos.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class DashboardService {
  private final JdbcClient jdbc;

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

  public Dashboard dashboard(UUID companyId, LocalDate from, LocalDate to, UUID memberId) {
    if (to == null) to = LocalDate.now();
    if (from == null) from = to.minusDays(29);
    if (to.isBefore(from)) throw ApiException.invalid("to", "INVALID_RANGE", "Bitmə tarixi başlanğıcdan əvvəl ola bilməz");
    if (from.plusDays(731).isBefore(to)) throw ApiException.invalid("to", "RANGE_TOO_LARGE", "Aralıq 2 ildən çox ola bilməz");
    var f = java.sql.Timestamp.from(from.atStartOfDay().toInstant(ZoneOffset.UTC));
    var t = java.sql.Timestamp.from(to.plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC));
    String live = "status NOT IN ('CANCELLED','REJECTED','EXPIRED')";

    long bookings = count("SELECT count(*) FROM bookings WHERE company_id = :c AND created_at >= :f AND created_at < :t", "c", companyId, "f", f, "t", t);
    long fresh = count("SELECT count(*) FROM bookings WHERE company_id = :c AND status = 'NEW'", "c", companyId);
    long confirmed = count("SELECT count(*) FROM bookings WHERE company_id = :c AND status = 'CONFIRMED'", "c", companyId);
    long tours = count("SELECT count(*) FROM tours WHERE company_id = :c AND status IN ('PUBLISHED','SOLD_OUT')", "c", companyId);
    long leads = count("SELECT count(*) FROM leads WHERE company_id = :c AND created_at >= :f AND created_at < :t", "c", companyId, "f", f, "t", t);
    long openTasks = count("SELECT count(*) FROM tasks WHERE company_id = :c AND completed_at IS NULL AND (CAST(:m AS uuid) IS NULL OR assignee_member_id = CAST(:m AS uuid))", "c", companyId, "m", memberId);
    long overdue = count("SELECT count(*) FROM tasks WHERE company_id = :c AND completed_at IS NULL AND due_at < now() AND (CAST(:m AS uuid) IS NULL OR assignee_member_id = CAST(:m AS uuid))", "c", companyId, "m", memberId);
    List<Money> sales = money("SELECT currency, sum(total) FROM bookings WHERE company_id = :c AND " + live + " AND created_at >= :f AND created_at < :t GROUP BY currency ORDER BY currency", "c", companyId, "f", f, "t", t);
    List<Money> revenue = money("SELECT currency, sum(amount) FROM payments WHERE company_id = :c AND voided_at IS NULL AND paid_at >= :f AND paid_at < :t GROUP BY currency ORDER BY currency", "c", companyId, "f", f, "t", t);
    List<Money> refunds = money("SELECT currency, sum(amount) FROM refunds WHERE company_id = :c AND status = 'COMPLETED' AND refunded_at >= :f AND refunded_at < :t GROUP BY currency ORDER BY currency", "c", companyId, "f", f, "t", t);
    List<Money> expenses = money("SELECT currency, sum(amount) FROM expenses WHERE company_id = :c AND deleted_at IS NULL AND incurred_on BETWEEN :fd AND :td GROUP BY currency ORDER BY currency", "c", companyId, "fd", from, "td", to);
    List<Money> receivables = money("SELECT currency, sum(total - (paid_amount - refunded_amount)) FROM bookings WHERE company_id = :c AND " + live + " AND total > paid_amount - refunded_amount GROUP BY currency ORDER BY currency", "c", companyId);

    // daily series (zero filled by generate_series)
    Map<LocalDate, Long> counts = new HashMap<>();
    Map<LocalDate, List<Money>> salesByDay = new HashMap<>();
    jdbc.sql("SELECT created_at::date AS d, count(*) FROM bookings WHERE company_id = :c AND created_at >= :f AND created_at < :t GROUP BY 1").param("c", companyId).param("f", f).param("t", t)
        .query((rs, n) -> { counts.put(rs.getObject(1, LocalDate.class), rs.getLong(2)); return 0; }).list();
    jdbc.sql("SELECT created_at::date AS d, currency, sum(total) FROM bookings WHERE company_id = :c AND " + live + " AND created_at >= :f AND created_at < :t GROUP BY 1, 2").param("c", companyId).param("f", f).param("t", t)
        .query((rs, n) -> { salesByDay.computeIfAbsent(rs.getObject(1, LocalDate.class), k -> new ArrayList<>()).add(new Money(rs.getString(2), rs.getBigDecimal(3))); return 0; }).list();
    List<SeriesPoint> series = new ArrayList<>();
    for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) series.add(new SeriesPoint(d, counts.getOrDefault(d, 0L), salesByDay.getOrDefault(d, List.of())));

    List<Kpi> bySource = jdbc.sql("SELECT source, currency, count(*), sum(total) FROM bookings WHERE company_id = :c AND created_at >= :f AND created_at < :t GROUP BY source, currency ORDER BY source").param("c", companyId).param("f", f).param("t", t)
        .query((rs, n) -> new Object[] {rs.getString(1), rs.getString(2), rs.getLong(3), rs.getBigDecimal(4)}).list().stream()
        .collect(Collectors.groupingBy(r -> (String) r[0], LinkedHashMap::new, Collectors.toList())).entrySet().stream()
        .map(e -> new Kpi(e.getKey(), e.getValue().stream().mapToLong(r -> (long) r[2]).sum(), e.getValue().stream().map(r -> new Money((String) r[1], (BigDecimal) r[3])).toList())).toList();

    List<Activity> recent = new ArrayList<>(jdbc.sql(
            """
            SELECT e.kind, b.code, b.service_title, e.to_status, e.body, b.id, e.created_at FROM booking_events e JOIN bookings b ON b.id = e.booking_id
            WHERE b.company_id = :c AND e.kind IN ('CREATED','STATUS','PAYMENT','REFUND') ORDER BY e.created_at DESC LIMIT 12
            """)
        .param("c", companyId).query((rs, n) -> new Activity("booking." + rs.getString(1).toLowerCase(), rs.getString(2) + " — " + rs.getString(3), rs.getString(4) != null ? rs.getString(4) : rs.getString(5), "/bookings/" + rs.getObject(6), rs.getTimestamp(7).toInstant())).list());
    recent.addAll(jdbc.sql("SELECT id, title, contact_name, created_at FROM leads WHERE company_id = :c ORDER BY created_at DESC LIMIT 5").param("c", companyId)
        .query((rs, n) -> new Activity("lead.created", rs.getString(2), rs.getString(3), "/leads/" + rs.getObject(1), rs.getTimestamp(4).toInstant())).list());
    recent.sort(Comparator.comparing(Activity::at).reversed());
    List<Activity> top = recent.size() > 15 ? recent.subList(0, 15) : recent;

    List<UpcomingDeparture> upcoming = jdbc.sql(
            """
            SELECT t.id, t.title, d.departure_date, d.capacity, d.held + d.confirmed FROM tour_departures d JOIN tours t ON t.id = d.tour_id
            WHERE t.company_id = :c AND d.status = 'OPEN' AND d.departure_date >= current_date AND t.status IN ('PUBLISHED','SOLD_OUT') ORDER BY d.departure_date LIMIT 8
            """)
        .param("c", companyId).query((rs, n) -> new UpcomingDeparture(rs.getObject(1, UUID.class), rs.getString(2), rs.getObject(3, LocalDate.class), rs.getInt(4), rs.getInt(5))).list();
    return new Dashboard(from, to, bookings, fresh, confirmed, tours, leads, openTasks, overdue, sales, revenue, refunds, expenses, receivables, series, bySource, top, upcoming);
  }

  // ---------------- reports ----------------
  public List<ReportRow> report(UUID companyId, String type, String groupBy, LocalDate from, LocalDate to) {
    if (to == null) to = LocalDate.now();
    if (from == null) from = to.minusMonths(11).withDayOfMonth(1);
    var f = java.sql.Timestamp.from(from.atStartOfDay().toInstant(ZoneOffset.UTC));
    var t = java.sql.Timestamp.from(to.plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC));
    String live = "b.status NOT IN ('CANCELLED','REJECTED','EXPIRED')";
    String sql = switch (type) {
      case "sales" -> {
        String key = switch (groupBy == null ? "month" : groupBy) {
          case "tour" -> "COALESCE(b.tour_id::text, 'custom')";
          case "source" -> "b.source";
          case "category" -> "COALESCE(sc.code, 'CUSTOM')";
          case "customer" -> "b.customer_id::text";
          default -> "to_char(b.created_at, 'YYYY-MM')";
        };
        String label = switch (groupBy == null ? "month" : groupBy) {
          case "tour" -> "COALESCE(max(b.service_title), 'Fərdi xidmət')";
          case "source" -> "b.source";
          case "category" -> "COALESCE(max(sc.name_az), 'Fərdi xidmət')";
          case "customer" -> "max(cu.full_name)";
          default -> "to_char(b.created_at, 'YYYY-MM')";
        };
        yield "SELECT " + key + " AS k, " + label + " AS l, count(*) AS n, b.currency, sum(b.total) AS amount FROM bookings b LEFT JOIN tours tr ON tr.id = b.tour_id LEFT JOIN service_categories sc ON sc.id = tr.category_id JOIN customers cu ON cu.id = b.customer_id "
            + "WHERE b.company_id = :c AND " + live + " AND b.created_at >= :f AND b.created_at < :t GROUP BY " + key + ", b.currency ORDER BY " + ("month".equals(groupBy) || groupBy == null ? "k" : "amount DESC") + " LIMIT 500";
      }
      case "bookings" -> "SELECT b.status AS k, b.status AS l, count(*) AS n, b.currency, sum(b.total) AS amount FROM bookings b WHERE b.company_id = :c AND b.created_at >= :f AND b.created_at < :t GROUP BY b.status, b.currency ORDER BY b.status";
      case "customers" -> "SELECT to_char(cu.created_at, 'YYYY-MM') AS k, to_char(cu.created_at, 'YYYY-MM') AS l, count(*) AS n, 'AZN' AS currency, 0::numeric AS amount FROM customers cu WHERE cu.company_id = :c AND cu.deleted_at IS NULL AND cu.created_at >= :f AND cu.created_at < :t GROUP BY 1 ORDER BY 1";
      case "commission" -> "SELECT to_char(r.created_at, 'YYYY-MM') AS k, r.status AS l, count(*) AS n, r.currency, sum(r.amount) AS amount FROM commission_records r WHERE r.company_id = :c AND r.created_at >= :f AND r.created_at < :t GROUP BY 1, 2, 4 ORDER BY 1, 2";
      case "expenses" -> "SELECT e.category AS k, e.category AS l, count(*) AS n, e.currency, sum(e.amount) AS amount FROM expenses e WHERE e.company_id = :c AND e.deleted_at IS NULL AND e.incurred_on BETWEEN :fd AND :td GROUP BY e.category, e.currency ORDER BY amount DESC";
      default -> throw ApiException.invalid("type", "INVALID_REPORT", "Hesabat növü yanlışdır");
    };
    var spec = jdbc.sql(sql).param("c", companyId);
    if (sql.contains(":fd")) spec = spec.param("fd", from).param("td", to);
    else spec = spec.param("f", f).param("t", t);
    return spec.query((rs, n) -> new ReportRow(rs.getString("k"), rs.getString("l"), rs.getLong("n"), rs.getString("currency"), rs.getBigDecimal("amount"))).list();
  }
}
