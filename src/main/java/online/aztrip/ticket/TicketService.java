package online.aztrip.ticket;

import java.security.SecureRandom;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import online.aztrip.audit.AuditService;
import online.aztrip.common.ApiException;
import online.aztrip.common.AppProperties;
import online.aztrip.common.Ids;
import online.aztrip.notification.EmailService;
import online.aztrip.security.CurrentUser;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * QR tickets. The QR holds nothing but an unguessable code; every fact lives here, so a cancelled ticket stops working the
 * moment it is cancelled and a ticket cannot be forged.
 */
@Service
@RequiredArgsConstructor
public class TicketService {
  private static final SecureRandom RANDOM = new SecureRandom();
  private static final ZoneId BAKU = ZoneId.of("Asia/Baku");
  private static final Pattern CODE = Pattern.compile("[A-Za-z0-9_-]{16,24}");
  private static final Set<String> LIVE_BOOKING = Set.of("CONFIRMED", "IN_PROGRESS", "COMPLETED");

  private final JdbcClient jdbc;
  private final EmailService email;
  private final AuditService audit;
  private final AppProperties props;

  // ---------- DTOs ----------
  public record TicketItem(UUID id, String code, int seq, String holderName, String status, Instant usedAt) {}
  public record TicketList(List<TicketItem> tickets, int used, int active, String key, String link) {}
  public record SetView(String title, String company, LocalDate serviceDate, LocalDate serviceEndDate, String contactName, List<TicketItem> tickets) {}
  public record SingleView(String title, String company, LocalDate serviceDate, LocalDate serviceEndDate, String holderName, String bookingCode, int seq, int total, String status) {}
  public record ScanTicket(String code, int seq, int total, String holderName, String bookingCode, UUID bookingId, String title, LocalDate serviceDate, String contactName, int people, Instant usedAt, int bookingUsed, int bookingTotal) {}
  public record ScanResult(String result, String message, String warning, ScanTicket ticket) {}
  public record ScanLog(Instant at, String result, String title, String holderName, int seq, String by) {}

  private static String token(int bytes) {
    byte[] b = new byte[bytes];
    RANDOM.nextBytes(b);
    return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
  }

  /** The text inside the QR: a link, so a phone camera opens the ticket and the scanner reads the last segment. */
  public String qrText(String code) {
    return props.getUrls().getMarketplace() + "/t/" + code;
  }

  static String extractCode(String raw) {
    if (raw == null) return null;
    String s = raw.trim();
    int q = s.indexOf('?');
    if (q >= 0) s = s.substring(0, q);
    while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
    s = s.substring(s.lastIndexOf('/') + 1);
    return CODE.matcher(s).matches() ? s : null;
  }

  // ---------- issuing ----------
  private record BookingFacts(UUID companyId, String status, String code, String title, String contactName, String contactEmail, int people, String key) {}

  private BookingFacts facts(UUID bookingId) {
    return jdbc.sql("SELECT company_id, status, code, service_title, contact_name, contact_email, GREATEST(adults + children, 1), ticket_key FROM bookings WHERE id = :b FOR UPDATE")
        .param("b", bookingId)
        .query((rs, n) -> new BookingFacts(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6), rs.getInt(7), rs.getString(8)))
        .optional().orElseThrow(() -> ApiException.notFound("BOOKING_NOT_FOUND", "Rezervasiya tapılmadı"));
  }

  /** Creates the missing tickets of a confirmed booking (one per person). Safe to call again. Returns how many were created. */
  @Transactional
  public int issue(UUID bookingId, boolean notify) {
    BookingFacts b = facts(bookingId);
    if (!LIVE_BOOKING.contains(b.status())) return 0;
    String key = b.key();
    if (key == null) {
      key = token(18);
      jdbc.sql("UPDATE bookings SET ticket_key = :k WHERE id = :b").param("k", key).param("b", bookingId).update();
    }
    List<String> names = jdbc.sql("SELECT full_name FROM booking_travelers WHERE booking_id = :b ORDER BY is_lead DESC, created_at, id").param("b", bookingId).query(String.class).list();
    int created = 0;
    for (int seq = 1; seq <= b.people(); seq++) {
      created += jdbc.sql(
              """
              INSERT INTO tickets (id, code, company_id, booking_id, seq, holder_name) VALUES (:id, :code, :c, :b, :s, :n)
              ON CONFLICT (booking_id, seq) DO NOTHING
              """)
          .param("id", Ids.next()).param("code", token(16)).param("c", b.companyId()).param("b", bookingId).param("s", seq).param("n", seq <= names.size() ? names.get(seq - 1) : null).update();
    }
    if (created > 0 && notify) sendEmail(b, key);
    return created;
  }

  @Transactional
  public void send(UUID companyId, UUID bookingId) {
    BookingFacts b = facts(bookingId);
    if (!b.companyId().equals(companyId)) throw ApiException.notFound("BOOKING_NOT_FOUND", "Rezervasiya tapılmadı");
    if (b.contactEmail() == null || b.contactEmail().isBlank()) throw ApiException.conflict("NO_EMAIL", "Rezervasiyada e-poçt ünvanı yoxdur");
    issue(bookingId, false);
    sendEmail(b, jdbc.sql("SELECT ticket_key FROM bookings WHERE id = :b").param("b", bookingId).query(String.class).single());
    audit.log("ticket.sent", "BOOKING", bookingId, companyId, null);
  }

  private void sendEmail(BookingFacts b, String key) {
    if (b.contactEmail() == null || b.contactEmail().isBlank()) return;
    String link = props.getUrls().getMarketplace() + "/tickets/" + key;
    email.queue(b.contactEmail(), "AzTrip: biletləriniz hazırdır (" + b.code() + ")",
        "Salam " + b.contactName() + ",\n\n" + b.title() + " üçün " + b.people() + " nəfərlik QR biletləriniz hazırdır.\n\nBiletləri bu linkdə tapın və girişdə QR kodu göstərin:\n" + link
            + "\n\nHər bileti ayrıca göndərmək də olar: linkdəki hər bilet öz ünvanına malikdir.");
  }

  /** Cancelled or rejected bookings lose their tickets; a used ticket stays as a record of the visit. */
  @Transactional
  public void voidAll(UUID bookingId) {
    jdbc.sql("UPDATE tickets SET status = 'VOID' WHERE booking_id = :b AND status = 'ISSUED'").param("b", bookingId).update();
  }

  @Transactional
  public void voidOne(UUID companyId, UUID ticketId) {
    int n = jdbc.sql("UPDATE tickets SET status = 'VOID' WHERE id = :t AND company_id = :c AND status = 'ISSUED'").param("t", ticketId).param("c", companyId).update();
    if (n == 0) throw ApiException.conflict("TICKET_NOT_VOIDABLE", "Yalnız istifadə olunmamış bileti ləğv etmək olar");
    audit.log("ticket.void", "TICKET", ticketId, companyId, null);
  }

  /** Undoes a mistaken scan so the ticket can be scanned again. */
  @Transactional
  public void undo(UUID companyId, UUID ticketId) {
    int n = jdbc.sql("UPDATE tickets SET status = 'ISSUED', used_at = NULL, used_by = NULL WHERE id = :t AND company_id = :c AND status = 'USED'").param("t", ticketId).param("c", companyId).update();
    if (n == 0) throw ApiException.conflict("TICKET_NOT_USED", "Bilet istifadə olunmuş kimi qeyd edilməyib");
    audit.log("ticket.undo", "TICKET", ticketId, companyId, null);
  }

  // ---------- reading ----------
  @Transactional(readOnly = true)
  public TicketList list(UUID companyId, UUID bookingId) {
    // the key is NULL until tickets exist, so the row is wrapped: a bare NULL would read as "no such booking"
    String key = jdbc.sql("SELECT ticket_key FROM bookings WHERE id = :b AND company_id = :c").param("b", bookingId).param("c", companyId).query((rs, n) -> new String[] {rs.getString(1)}).optional()
        .orElseThrow(() -> ApiException.notFound("BOOKING_NOT_FOUND", "Rezervasiya tapılmadı"))[0];
    List<TicketItem> items = itemsOf(bookingId);
    int used = (int) items.stream().filter(t -> t.status().equals("USED")).count();
    int active = (int) items.stream().filter(t -> !t.status().equals("VOID")).count();
    return new TicketList(items, used, active, key, key == null ? null : props.getUrls().getMarketplace() + "/tickets/" + key);
  }

  private List<TicketItem> itemsOf(Object bookingId) {
    return jdbc.sql("SELECT id, code, seq, holder_name, status, used_at FROM tickets WHERE booking_id = :b ORDER BY seq").param("b", bookingId)
        .query((rs, n) -> new TicketItem(rs.getObject(1, UUID.class), rs.getString(2), rs.getInt(3), rs.getString(4), rs.getString(5), rs.getTimestamp(6) == null ? null : rs.getTimestamp(6).toInstant()))
        .list();
  }

  /** What the holder sees: the booking's tickets behind the key from the e-mail. */
  @Transactional(readOnly = true)
  public SetView publicSet(String key) {
    var b = jdbc.sql("SELECT b.id, b.service_title, c.brand_name, b.service_date, b.service_end_date, b.contact_name FROM bookings b JOIN companies c ON c.id = b.company_id WHERE b.ticket_key = :k")
        .param("k", key)
        .query((rs, n) -> new Object[] {rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getObject(4, LocalDate.class), rs.getObject(5, LocalDate.class), rs.getString(6)})
        .optional().orElseThrow(() -> ApiException.notFound("TICKETS_NOT_FOUND", "Biletlər tapılmadı"));
    List<TicketItem> list = itemsOf(b[0]);
    return new SetView((String) b[1], (String) b[2], (LocalDate) b[3], (LocalDate) b[4], (String) b[5], list);
  }

  /** One ticket, with no other person's data, for sharing with a guest. */
  @Transactional(readOnly = true)
  public SingleView publicOne(String code) {
    if (code == null || !CODE.matcher(code).matches()) throw ApiException.notFound("TICKET_NOT_FOUND", "Bilet tapılmadı");
    return jdbc.sql(
            """
            SELECT b.service_title, c.brand_name, b.service_date, b.service_end_date, t.holder_name, b.code, t.seq, t.status,
                   (SELECT count(*) FROM tickets x WHERE x.booking_id = t.booking_id AND x.status <> 'VOID')
            FROM tickets t JOIN bookings b ON b.id = t.booking_id JOIN companies c ON c.id = t.company_id WHERE t.code = :c
            """)
        .param("c", code)
        .query((rs, n) -> new SingleView(rs.getString(1), rs.getString(2), rs.getObject(3, LocalDate.class), rs.getObject(4, LocalDate.class), rs.getString(5), rs.getString(6), rs.getInt(7), rs.getInt(9), rs.getString(8)))
        .optional().orElseThrow(() -> ApiException.notFound("TICKET_NOT_FOUND", "Bilet tapılmadı"));
  }

  // ---------- scanning ----------
  private record Row(UUID id, UUID bookingId, String status, int seq, String holder, String code, String title, LocalDate sd, LocalDate ed, String contact, int people, String bookingStatus, boolean unpaid, Instant usedAt) {}

  @Transactional
  public ScanResult scan(UUID companyId, String raw) {
    String code = extractCode(raw);
    Row t = code == null ? null : jdbc.sql(
            """
            SELECT t.id, t.booking_id, t.status, t.seq, t.holder_name, b.code, b.service_title, b.service_date, b.service_end_date, b.contact_name, b.adults + b.children,
                   b.status, (b.total > 0 AND b.paid_amount - b.refunded_amount < b.total), t.used_at
            FROM tickets t JOIN bookings b ON b.id = t.booking_id WHERE t.code = :c AND t.company_id = :co
            """)
        .param("c", code).param("co", companyId)
        .query((rs, n) -> new Row(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getInt(4), rs.getString(5), rs.getString(6), rs.getString(7), rs.getObject(8, LocalDate.class),
            rs.getObject(9, LocalDate.class), rs.getString(10), rs.getInt(11), rs.getString(12), rs.getBoolean(13), rs.getTimestamp(14) == null ? null : rs.getTimestamp(14).toInstant()))
        .optional().orElse(null);
    if (t == null) {
      log(companyId, null, null, "NOT_FOUND");
      return new ScanResult("NOT_FOUND", "Bu QR kod bu şirkətin bileti deyil", null, null);
    }
    boolean live = LIVE_BOOKING.contains(t.bookingStatus());
    if (t.status().equals("VOID") || !live) {
      log(companyId, t.id(), t.bookingId(), "VOID");
      return new ScanResult("VOID", "Bilet ləğv edilib", null, view(t, code, null));
    }
    if (t.status().equals("USED")) {
      log(companyId, t.id(), t.bookingId(), "ALREADY_USED");
      return new ScanResult("ALREADY_USED", "Bilet artıq istifadə olunub", null, view(t, code, t.usedAt()));
    }
    int n = jdbc.sql("UPDATE tickets SET status = 'USED', used_at = now(), used_by = :u WHERE id = :t AND status = 'ISSUED'").param("u", CurrentUser.userId()).param("t", t.id()).update();
    if (n == 0) { // someone else scanned it a moment ago
      log(companyId, t.id(), t.bookingId(), "ALREADY_USED");
      return new ScanResult("ALREADY_USED", "Bilet artıq istifadə olunub", null, view(t, code, Instant.now()));
    }
    log(companyId, t.id(), t.bookingId(), "OK");
    LocalDate today = LocalDate.now(BAKU);
    String warning = null;
    if (t.sd() != null && (today.isBefore(t.sd()) || today.isAfter(t.ed() != null ? t.ed() : t.sd())))
      warning = "Bilet başqa tarix üçündür: " + t.sd().format(java.time.format.DateTimeFormatter.ofPattern("dd.MM.yyyy"));
    if (t.unpaid()) warning = (warning == null ? "" : warning + ". ") + "Ödənişi tam deyil";
    return new ScanResult("OK", "Giriş olar", warning, view(t, code, Instant.now()));
  }

  private ScanTicket view(Row t, String code, Instant usedAt) {
    int[] c = jdbc.sql("SELECT count(*) FILTER (WHERE status = 'USED'), count(*) FILTER (WHERE status <> 'VOID') FROM tickets WHERE booking_id = :b").param("b", t.bookingId())
        .query((rs, n) -> new int[] {rs.getInt(1), rs.getInt(2)}).single();
    return new ScanTicket(code, t.seq(), c[1], t.holder(), t.code(), t.bookingId(), t.title(), t.sd(), t.contact(), t.people(), usedAt, c[0], c[1]);
  }

  private void log(UUID companyId, UUID ticketId, UUID bookingId, String result) {
    jdbc.sql("INSERT INTO ticket_scans (id, company_id, ticket_id, booking_id, result, user_id) VALUES (:id, :c, :t, :b, :r, :u)")
        .param("id", Ids.next()).param("c", companyId).param("t", ticketId).param("b", bookingId).param("r", result).param("u", CurrentUser.userId()).update();
  }

  @Transactional(readOnly = true)
  public List<ScanLog> recent(UUID companyId, int limit) {
    return jdbc.sql(
            """
            SELECT s.created_at, s.result, b.service_title, t.holder_name, t.seq, u.full_name
            FROM ticket_scans s LEFT JOIN tickets t ON t.id = s.ticket_id LEFT JOIN bookings b ON b.id = s.booking_id LEFT JOIN users u ON u.id = s.user_id
            WHERE s.company_id = :c ORDER BY s.created_at DESC LIMIT :l
            """)
        .param("c", companyId).param("l", Math.max(1, Math.min(limit, 100)))
        .query((rs, n) -> new ScanLog(rs.getTimestamp(1).toInstant(), rs.getString(2), rs.getString(3), rs.getString(4), rs.getInt(5), rs.getString(6)))
        .list();
  }
}
