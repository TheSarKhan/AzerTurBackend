package online.aztrip.booking;

import java.math.BigDecimal;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import online.aztrip.booking.BookingDtos.*;
import online.aztrip.common.*;
import online.aztrip.crm.CustomerService;
import online.aztrip.security.CurrentUser;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class BookingQueryService {
  private final JdbcClient jdbc;
  private final BookingService bookings;

  private static final String ROW_SELECT =
      "b.id, b.code, b.service_title, b.customer_id, b.contact_name AS customer_name, b.contact_phone, b.status, b.payment_status, b.source, b.currency, b.total, b.paid_amount - b.refunded_amount AS paid, "
          + "b.service_date, b.created_at, au.full_name AS assigned_name, b.hold_expires_at, "
          // asked for and not yet answered: the flag goes away once the booking is closed
          + "(b.status IN ('CONFIRMED','IN_PROGRESS') AND EXISTS (SELECT 1 FROM booking_events e WHERE e.booking_id = b.id AND e.body LIKE 'LƏĞV SORĞUSU%')) AS cancel_requested";
  private static final String ROW_FROM =
      "bookings b JOIN customers c ON c.id = b.customer_id LEFT JOIN company_members am ON am.id = b.assigned_member_id LEFT JOIN users au ON au.id = am.user_id";

  private static final RowMapper<BookingRow> ROW = (rs, n) -> new BookingRow(rs.getObject("id", UUID.class), rs.getString("code"), rs.getString("service_title"), rs.getObject("customer_id", UUID.class),
      rs.getString("customer_name"), contact(rs.getString("contact_phone")), rs.getString("status"), rs.getString("payment_status"), rs.getString("source"), rs.getString("currency"), rs.getBigDecimal("total"),
      rs.getBigDecimal("paid"), rs.getObject("service_date", LocalDate.class), rs.getTimestamp("created_at").toInstant(), rs.getString("assigned_name"),
      rs.getTimestamp("hold_expires_at") == null ? null : rs.getTimestamp("hold_expires_at").toInstant(), rs.getBoolean("cancel_requested"));

  /** A customer's phone or e-mail, for those allowed to see it. */
  private static String contact(String value) {
    return CurrentUser.has("customers.contact") ? value : null;
  }

  private static final Pattern PAYMENT_BODY = Pattern.compile("^(\\d+(?:\\.\\d+)?) ([A-Z]{3}) \\((\\w+)\\)$");

  /** Payment events are stored as "1443.20 USD (CASH)"; show them the way the rest of the page shows money. */
  static String readable(String kind, String body) {
    if (!"PAYMENT".equals(kind) || body == null) return body;
    Matcher m = PAYMENT_BODY.matcher(body);
    if (!m.matches()) return body;
    BigDecimal amount = new BigDecimal(m.group(1));
    DecimalFormatSymbols symbols = new DecimalFormatSymbols(Locale.ROOT);
    symbols.setGroupingSeparator(' ');
    symbols.setDecimalSeparator(',');
    String number = new DecimalFormat(amount.stripTrailingZeros().scale() > 0 ? "#,##0.00" : "#,##0", symbols).format(amount);
    String currency = switch (m.group(2)) { case "AZN" -> "₼"; case "USD" -> "$"; case "EUR" -> "€"; default -> m.group(2); };
    String method = switch (m.group(3)) { case "CASH" -> "Nağd"; case "BANK_TRANSFER" -> "Bank köçürməsi"; case "CARD_POS", "CARD" -> "Kart (POS)"; default -> "Digər"; };
    return "Ödəniş qeydə alındı: " + number + " " + currency + " (" + method + ")";
  }

  public record Filter(String q, String status, String paymentStatus, String source, UUID tourId, UUID assignee, UUID customerId, LocalDate createdFrom, LocalDate createdTo, LocalDate serviceFrom, LocalDate serviceTo) {}

  private SqlQuery filtered(UUID companyId, Filter f) {
    SqlQuery q = new SqlQuery(ROW_SELECT, ROW_FROM).where("b.company_id = :c", "c", companyId);
    if (f.q() != null && !f.q().isBlank()) {
      String like = "%" + f.q().trim().toLowerCase() + "%";
      String byContact = CurrentUser.has("customers.contact") ? " OR b.contact_phone LIKE :q OR lower(b.contact_email) LIKE :q" : "";
      q.where("(lower(b.code) LIKE :q OR lower(b.contact_name) LIKE :q OR lower(b.service_title) LIKE :q" + byContact + ")", "q", like);
    }
    q.whereIf(f.status(), "b.status = :st", "st");
    q.whereIf(f.paymentStatus(), "b.payment_status = :ps", "ps");
    q.whereIf(f.source(), "b.source = :src", "src");
    q.whereIf(f.tourId(), "b.tour_id = :tour", "tour");
    q.whereIf(f.assignee(), "b.assigned_member_id = :asg", "asg");
    q.whereIf(f.customerId(), "b.customer_id = :cu", "cu");
    if (f.createdFrom() != null) q.where("b.created_at >= :cf", "cf", java.sql.Timestamp.valueOf(f.createdFrom().atStartOfDay()));
    if (f.createdTo() != null) q.where("b.created_at < :ct", "ct", java.sql.Timestamp.valueOf(f.createdTo().plusDays(1).atStartOfDay()));
    if (f.serviceFrom() != null) q.where("b.service_date >= :sf", "sf", f.serviceFrom());
    if (f.serviceTo() != null) q.where("b.service_date <= :st2", "st2", f.serviceTo());
    return q;
  }

  public PageResponse<BookingRow> list(UUID companyId, Filter f, Paging paging, String sort) {
    String order = Sorts.order(sort, Map.of("createdAt", "b.created_at", "serviceDate", "b.service_date", "total", "b.total", "status", "b.status", "code", "b.code"), "b.created_at DESC", "b.id");
    return filtered(companyId, f).page(jdbc, paging, order, ROW);
  }

  public String exportCsv(UUID companyId, Filter f) {
    StringBuilder sb = new StringBuilder("﻿Kod,Xidmət,Müştəri,Telefon,Status,Ödəniş statusu,Mənbə,Valyuta,Cəmi,Ödənilib,Xidmət tarixi,Yaradılıb\n");
    for (BookingRow r : filtered(companyId, f).list(jdbc, "b.created_at DESC", 50000, ROW)) {
      sb.append(CustomerService.csv(r.code())).append(',').append(CustomerService.csv(r.serviceTitle())).append(',').append(CustomerService.csv(r.customerName())).append(',').append(CustomerService.csv(r.customerPhone())).append(',')
          .append(r.status()).append(',').append(r.paymentStatus()).append(',').append(r.source()).append(',').append(r.currency()).append(',').append(r.total()).append(',').append(r.paid()).append(',')
          .append(r.serviceDate() == null ? "" : r.serviceDate()).append(',').append(r.createdAt()).append('\n');
    }
    return sb.toString();
  }

  public BookingDetail detail(UUID companyId, UUID id) {
    var h = jdbc.sql(
            """
            SELECT b.*, c.full_name AS customer_name, au.full_name AS assigned_name
            FROM bookings b JOIN customers c ON c.id = b.customer_id LEFT JOIN company_members am ON am.id = b.assigned_member_id LEFT JOIN users au ON au.id = am.user_id
            WHERE b.id = :i AND b.company_id = :c
            """)
        .param("i", id).param("c", companyId).query((rs, n) -> {
          Map<String, Object> m = new HashMap<>();
          m.put("code", rs.getString("code")); m.put("source", rs.getString("source")); m.put("status", rs.getString("status")); m.put("ps", rs.getString("payment_status")); m.put("customerId", rs.getObject("customer_id", UUID.class));
          m.put("customerName", rs.getString("customer_name")); m.put("cn", rs.getString("contact_name")); m.put("cp", rs.getString("contact_phone")); m.put("ce", rs.getString("contact_email"));
          m.put("tour", rs.getObject("tour_id", UUID.class)); m.put("dep", rs.getObject("departure_id", UUID.class)); m.put("room", rs.getObject("room_option_id", UUID.class)); m.put("title", rs.getString("service_title"));
          m.put("sd", rs.getObject("service_date", LocalDate.class)); m.put("ed", rs.getObject("service_end_date", LocalDate.class)); m.put("cur", rs.getString("currency")); m.put("a", rs.getInt("adults"));
          m.put("ch", rs.getInt("children")); m.put("inf", rs.getInt("infants")); m.put("seats", rs.getInt("seats")); m.put("sub", rs.getBigDecimal("subtotal")); m.put("disc", rs.getBigDecimal("discount"));
          m.put("total", rs.getBigDecimal("total")); m.put("paid", rs.getBigDecimal("paid_amount")); m.put("ref", rs.getBigDecimal("refunded_amount")); m.put("cnote", rs.getString("customer_note"));
          m.put("inote", rs.getString("internal_note")); m.put("hold", rs.getTimestamp("hold_expires_at") == null ? null : rs.getTimestamp("hold_expires_at").toInstant()); m.put("asg", rs.getObject("assigned_member_id", UUID.class));
          m.put("asgName", rs.getString("assigned_name")); m.put("cancel", rs.getString("cancel_reason")); m.put("lead", rs.getObject("lead_id", UUID.class)); m.put("quot", rs.getObject("quotation_id", UUID.class));
          m.put("tr", rs.getObject("travel_request_id", UUID.class)); m.put("conf", rs.getTimestamp("confirmed_at") == null ? null : rs.getTimestamp("confirmed_at").toInstant());
          m.put("comp", rs.getTimestamp("completed_at") == null ? null : rs.getTimestamp("completed_at").toInstant()); m.put("canc", rs.getTimestamp("cancelled_at") == null ? null : rs.getTimestamp("cancelled_at").toInstant());
          m.put("created", rs.getTimestamp("created_at").toInstant()); m.put("ver", rs.getLong("version")); m.put("cperc", rs.getBigDecimal("commission_percent")); m.put("camt", rs.getBigDecimal("commission_amount"));
          return m;
        }).optional().orElseThrow(() -> ApiException.notFound("BOOKING_NOT_FOUND", "Rezervasiya tapılmadı"));

    List<ItemView> items = jdbc.sql("SELECT kind, description, quantity, unit_price, total FROM booking_items WHERE booking_id = :b ORDER BY CASE kind WHEN 'DISCOUNT' THEN 1 ELSE 0 END, description").param("b", id)
        .query((rs, n) -> new ItemView(rs.getString(1), rs.getString(2), rs.getInt(3), rs.getBigDecimal(4), rs.getBigDecimal(5))).list();
    List<TravelerView> travelers = jdbc.sql("SELECT id, full_name, passenger_type, birth_date, gender, citizenship, passport_number_enc, passport_expiry, is_lead FROM booking_travelers WHERE booking_id = :b ORDER BY is_lead DESC, created_at").param("b", id)
        .query((rs, n) -> new TravelerView(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getObject(4, LocalDate.class), rs.getString(5), rs.getString(6),
            rs.getString(7) == null ? null : "••••", rs.getObject(8, LocalDate.class), rs.getBoolean(9))).list();
    List<EventView> events = jdbc.sql("SELECT id, kind, from_status, to_status, body, actor_label, created_at FROM booking_events WHERE booking_id = :b ORDER BY created_at, id").param("b", id)
        .query((rs, n) -> new EventView(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4), readable(rs.getString(2), rs.getString(5)), rs.getString(6), rs.getTimestamp(7).toInstant())).list();
    List<PaymentView> payments = jdbc.sql("SELECT p.id, p.amount, p.currency, p.method, p.paid_at, p.reference, p.note, u.full_name, p.voided_at IS NOT NULL, p.void_reason FROM payments p LEFT JOIN users u ON u.id = p.recorded_by WHERE p.booking_id = :b ORDER BY p.paid_at, p.id")
        .param("b", id).query((rs, n) -> new PaymentView(rs.getObject(1, UUID.class), rs.getBigDecimal(2), rs.getString(3), rs.getString(4), rs.getTimestamp(5).toInstant(), rs.getString(6), rs.getString(7), rs.getString(8), rs.getBoolean(9), rs.getString(10))).list();
    List<RefundView> refunds = jdbc.sql("SELECT id, amount, currency, status, method, reason, refunded_at, created_at FROM refunds WHERE booking_id = :b ORDER BY created_at").param("b", id)
        .query((rs, n) -> new RefundView(rs.getObject(1, UUID.class), rs.getBigDecimal(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6), rs.getTimestamp(7) == null ? null : rs.getTimestamp(7).toInstant(), rs.getTimestamp(8).toInstant())).list();
    List<DocumentView> documents = jdbc.sql("SELECT d.id, d.file_id, f.original_name, d.kind, d.note, d.created_at FROM booking_documents d JOIN file_assets f ON f.id = d.file_id WHERE d.booking_id = :b ORDER BY d.created_at").param("b", id)
        .query((rs, n) -> new DocumentView(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4), rs.getString(5), rs.getTimestamp(6).toInstant())).list();
    String commissionStatus = jdbc.sql("SELECT status FROM commission_records WHERE booking_id = :b").param("b", id).query(String.class).optional().orElse(null);
    CommissionView commission = commissionStatus == null ? null : new CommissionView((BigDecimal) h.get("cperc"), (BigDecimal) h.get("camt"), commissionStatus);

    BigDecimal total = (BigDecimal) h.get("total"), paid = (BigDecimal) h.get("paid"), refunded = (BigDecimal) h.get("ref");
    String status = (String) h.get("status");
    List<String> actions = new ArrayList<>();
    if (CurrentUser.has("bookings.confirm")) actions.addAll(BookingService.TRANSITIONS.getOrDefault(status, Set.of()).stream()
        .filter(a -> !a.equals("COMPLETE") || total.subtract(paid.subtract(refunded)).signum() <= 0).sorted().toList());
    boolean active = !Set.of("CANCELLED", "REJECTED", "EXPIRED").contains(status);
    if (CurrentUser.has("payments.record")) {
      if (active && total.subtract(paid.subtract(refunded)).signum() > 0) actions.add("RECORD_PAYMENT");
      if (paid.subtract(refunded).signum() > 0) actions.add("REQUEST_REFUND");
    }
    return new BookingDetail(id, (String) h.get("code"), (String) h.get("source"), status, (String) h.get("ps"), (UUID) h.get("customerId"), (String) h.get("customerName"), (String) h.get("cn"), contact((String) h.get("cp")),
        contact((String) h.get("ce")), (UUID) h.get("tour"), (UUID) h.get("dep"), (UUID) h.get("room"), (String) h.get("title"), (LocalDate) h.get("sd"), (LocalDate) h.get("ed"), (String) h.get("cur"), (int) h.get("a"),
        (int) h.get("ch"), (int) h.get("inf"), (int) h.get("seats"), (BigDecimal) h.get("sub"), (BigDecimal) h.get("disc"), total, paid, refunded, active ? total.subtract(paid.subtract(refunded)) : BigDecimal.ZERO, (String) h.get("cnote"),
        (String) h.get("inote"), (Instant) h.get("hold"), (UUID) h.get("asg"), (String) h.get("asgName"), (String) h.get("cancel"), (UUID) h.get("lead"), (UUID) h.get("quot"), (UUID) h.get("tr"), (Instant) h.get("conf"),
        (Instant) h.get("comp"), (Instant) h.get("canc"), (Instant) h.get("created"), (long) h.get("ver"), items, travelers, events, payments, refunds, documents, commission, actions,
        Set.of("CONFIRMED", "IN_PROGRESS").contains(status) && events.stream().anyMatch(e -> e.body() != null && e.body().startsWith("LƏĞV SORĞUSU")));
  }

  // ---------------- customer facing ----------------
  public TrackingView track(UUID bookingId) {
    var h = jdbc.sql(
            """
            SELECT b.code, b.status, b.payment_status, b.service_title, b.service_date, b.service_end_date, b.currency, b.total, b.paid_amount - b.refunded_amount AS paid, b.adults, b.children, b.infants,
              b.hold_expires_at, b.created_at, c.brand_name, c.phone, c.email, b.cancel_reason
            FROM bookings b JOIN companies c ON c.id = b.company_id WHERE b.id = :b
            """)
        .param("b", bookingId).query((rs, n) -> new Object[] {rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getObject(5, LocalDate.class), rs.getObject(6, LocalDate.class), rs.getString(7),
            rs.getBigDecimal(8), rs.getBigDecimal(9), rs.getInt(10), rs.getInt(11), rs.getInt(12), rs.getTimestamp(13) == null ? null : rs.getTimestamp(13).toInstant(), rs.getTimestamp(14).toInstant(),
            new CompanyContact(rs.getString(15), rs.getString(16), rs.getString(17)), rs.getString(18)}).single();
    // Internal notes never leave the company: customers only see status, payment and system milestones.
    List<EventView> timeline = jdbc.sql("SELECT id, kind, from_status, to_status, body, actor_label, created_at FROM booking_events WHERE booking_id = :b AND kind IN ('CREATED','STATUS','PAYMENT','REFUND','SYSTEM') ORDER BY created_at, id").param("b", bookingId)
        .query((rs, n) -> new EventView(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4), readable(rs.getString(2), rs.getString(5)), rs.getString(6), rs.getTimestamp(7).toInstant())).list();
    boolean requested = timeline.stream().anyMatch(e -> e.body() != null && e.body().startsWith("LƏĞV SORĞUSU"));
    List<PaymentView> payments = jdbc.sql("SELECT id, amount, currency, method, paid_at FROM payments WHERE booking_id = :b AND voided_at IS NULL ORDER BY paid_at").param("b", bookingId)
        .query((rs, n) -> new PaymentView(rs.getObject(1, UUID.class), rs.getBigDecimal(2), rs.getString(3), rs.getString(4), rs.getTimestamp(5).toInstant(), null, null, null, false, null)).list();
    List<ItemView> items = jdbc.sql("SELECT kind, description, quantity, unit_price, total FROM booking_items WHERE booking_id = :b").param("b", bookingId)
        .query((rs, n) -> new ItemView(rs.getString(1), rs.getString(2), rs.getInt(3), rs.getBigDecimal(4), rs.getBigDecimal(5))).list();
    String status = (String) h[1];
    String message = switch (status) {
      case "NEW", "PENDING_CONFIRMATION" -> "Sorğunuz şirkətə göndərilib və təsdiq gözləyir. Bu mərhələdə ödəniş alınmayıb.";
      case "CONFIRMED" -> "Rezervasiyanız şirkət tərəfindən təsdiqlənib. Ödənişi birbaşa şirkətə edirsiniz.";
      case "IN_PROGRESS" -> "Səyahət davam edir.";
      case "COMPLETED" -> "Səyahət tamamlanıb.";
      case "EXPIRED" -> "Təsdiq müddəti bitdiyi üçün sorğu bağlanıb.";
      case "REJECTED" -> "Şirkət sorğunu qəbul etmədi.";
      default -> "Rezervasiya ləğv edilib.";
    };
    BigDecimal total = (BigDecimal) h[7], paid = (BigDecimal) h[8];
    return new TrackingView((String) h[0], status, (String) h[2], (String) h[3], (LocalDate) h[4], (LocalDate) h[5], (String) h[6], total, paid, Set.of("CANCELLED", "REJECTED", "EXPIRED").contains(status) ? BigDecimal.ZERO : total.subtract(paid).max(BigDecimal.ZERO), (int) h[9], (int) h[10], (int) h[11],
        (Instant) h[12], (Instant) h[13], (CompanyContact) h[14], timeline, requested, payments, items, message,
        "REJECTED".equals(status) || "CANCELLED".equals(status) ? (String) h[15] : null);
  }

  public TrackingView trackByCode(String code, String contact) {
    return track(bookings.findByCodeAndContact(code, contact));
  }

  public PageResponse<CustomerBookingRow> forAccount(UUID userId, Paging paging) {
    SqlQuery q = new SqlQuery("b.id, b.code, b.service_title, b.status, b.payment_status, b.currency, b.total, b.service_date, c.brand_name, b.tour_id, b.created_at", "bookings b JOIN companies c ON c.id = b.company_id")
        .where("b.account_user_id = :u", "u", userId);
    return q.page(jdbc, paging, "b.created_at DESC, b.id", (rs, n) -> new CustomerBookingRow(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6), rs.getBigDecimal(7),
        rs.getObject(8, LocalDate.class), rs.getString(9), rs.getObject(10, UUID.class), rs.getTimestamp(11).toInstant()));
  }

  public UUID ownedByAccount(UUID userId, UUID bookingId) {
    return jdbc.sql("SELECT id FROM bookings WHERE id = :b AND account_user_id = :u").param("b", bookingId).param("u", userId).query(UUID.class).optional()
        .orElseThrow(() -> ApiException.notFound("BOOKING_NOT_FOUND", "Rezervasiya tapılmadı"));
  }
}
