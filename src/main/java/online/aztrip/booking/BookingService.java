package online.aztrip.booking;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;
import lombok.RequiredArgsConstructor;
import online.aztrip.audit.AuditService;
import online.aztrip.booking.BookingDtos.*;
import online.aztrip.catalog.CatalogDtos.Quote;
import online.aztrip.catalog.CatalogDtos.QuoteLine;
import online.aztrip.catalog.CatalogDtos.QuoteRequest;
import online.aztrip.catalog.PricingService;
import online.aztrip.common.*;
import online.aztrip.crm.CustomerService;
import online.aztrip.notification.EmailService;
import online.aztrip.notification.NotificationService;
import online.aztrip.security.CurrentUser;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class BookingService {
  private final JdbcClient jdbc;
  private final CustomerService customers;
  private final InventoryService inventory;
  private final PricingService pricing;
  private final CommissionService commission;
  private final AuditService audit;
  private final NotificationService notifications;
  private final EmailService email;
  private final Crypto crypto;
  private final AppProperties props;
  private final online.aztrip.ticket.TicketService tickets;

  private static final Set<String> MANUAL_SOURCES = Set.of("PHONE", "INSTAGRAM", "WHATSAPP", "OFFICE", "OTHER");
  private static final Set<String> METHODS = Set.of("CASH", "BANK_TRANSFER", "CARD_POS", "OTHER");
  private static final Set<String> OPEN = Set.of("NEW", "PENDING_CONFIRMATION", "CONFIRMED", "IN_PROGRESS");
  private static final Set<String> DEAD = Set.of("CANCELLED", "REJECTED", "EXPIRED");

  private record TourInfo(UUID companyId, String title, UUID categoryId, String currency, String status, String companyStatus, int holdHours, String companyName, String companyPhone, String companyEmail) {}

  private TourInfo tourInfo(UUID tourId) {
    return jdbc.sql(
            """
            SELECT t.company_id, t.title, t.category_id, t.currency, t.status, c.status AS cstatus, c.hold_hours, c.brand_name, c.phone, c.email
            FROM tours t JOIN companies c ON c.id = t.company_id WHERE t.id = :t
            """)
        .param("t", tourId)
        .query((rs, n) -> new TourInfo(rs.getObject(1, UUID.class), rs.getString(2), rs.getObject(3, UUID.class), rs.getString(4), rs.getString(5), rs.getString(6), rs.getInt(7), rs.getString(8), rs.getString(9), rs.getString(10)))
        .optional().orElseThrow(() -> ApiException.notFound("TOUR_NOT_FOUND", "Tur tapılmadı"));
  }

  private String nextCode() {
    return jdbc.sql("SELECT 'AZT-' || to_char(now(), 'YYYY') || '-' || nextval('booking_code_seq')").query(String.class).single();
  }

  // =============================== marketplace booking ===============================
  @Transactional
  public BookingConfirmation createPublic(CreateBookingRequest r, String idempotencyKey, UUID accountUserId) {
    if (idempotencyKey != null && !idempotencyKey.isBlank()) {
      String hash = Crypto.sha256(idempotencyKey.trim());
      int inserted = jdbc.sql("INSERT INTO idempotency_keys (id, scope, key_hash) VALUES (:id, 'booking', :h) ON CONFLICT (scope, key_hash) DO NOTHING").param("id", Ids.next()).param("h", hash).update();
      if (inserted == 0) {
        UUID existing = jdbc.sql("SELECT result_id FROM idempotency_keys WHERE scope = 'booking' AND key_hash = :h").param("h", hash).query(UUID.class).optional().orElse(null);
        if (existing != null) return confirmation(existing);
        throw ApiException.conflict("REQUEST_IN_PROGRESS", "Sorğu artıq emal olunur");
      }
    }
    online.aztrip.common.Travelers.check(r.adults(), r.children(), r.infants());
    TourInfo t = tourInfo(r.tourId());
    if (!"PUBLISHED".equals(t.status()) || !"APPROVED".equals(t.companyStatus())) throw ApiException.conflict("TOUR_UNAVAILABLE", "Bu tur hazırda rezervasiya üçün açıq deyil");
    Quote quote = pricing.quote(r.tourId(), new QuoteRequest(r.departureId(), r.roomOptionId(), r.adults(), r.children(), r.infants(), r.packages()));
    int travelerCount = r.adults() + r.children() + r.infants();
    if (r.travelers() != null && r.travelers().size() > travelerCount) throw ApiException.invalid("travelers", "TOO_MANY_TRAVELERS", "Səyahətçi sayı seçilmiş say ilə uyğun deyil");

    UUID companyId = t.companyId();
    UUID customerId = customers.findOrCreate(companyId, r.contact().name(), r.contact().phone(), r.contact().email(), "MARKETPLACE", accountUserId);
    var dates = jdbc.sql("SELECT departure_date, return_date FROM tour_departures WHERE id = :d").param("d", r.departureId()).query((rs, n) -> new LocalDate[] {rs.getObject(1, LocalDate.class), rs.getObject(2, LocalDate.class)}).single();
    if (dates[0] == null) { // dateless service: the day is only a wish until the company answers
      if (r.preferredDate() == null) throw ApiException.invalid("preferredDate", "REQUIRED", "Gediş tarixini yazın");
      if (r.preferredEndDate() == null) throw ApiException.invalid("preferredEndDate", "REQUIRED", "Qayıdış tarixini yazın");
      if (r.preferredDate().isBefore(LocalDate.now())) throw ApiException.invalid("preferredDate", "PAST_DATE", "Keçmiş tarix seçmək olmaz");
      if (r.preferredEndDate().isBefore(r.preferredDate())) throw ApiException.invalid("preferredEndDate", "BEFORE_START", "Qayıdış tarixi gedişdən əvvəl ola bilməz");
      dates = new LocalDate[] {r.preferredDate(), r.preferredEndDate()};
    }
    BigDecimal percent = commission.resolvePercent(companyId, t.categoryId(), "MARKETPLACE");
    UUID id = Ids.next();
    String code = nextCode();
    Instant holdExpires = Instant.now().plusSeconds(t.holdHours() * 3600L);
    jdbc.sql(
            """
            INSERT INTO bookings (id, code, company_id, source, status, payment_status, customer_id, account_user_id, tour_id, departure_id, room_option_id, service_title, service_date, service_end_date,
              currency, adults, children, infants, seats, packages, subtotal, discount, total, commission_percent, commission_amount, contact_name, contact_phone, contact_email, customer_note, hold_expires_at, created_by)
            VALUES (:id, :code, :c, 'MARKETPLACE', 'NEW', 'UNPAID', :cu, :acc, :tour, :dep, :room, :title, :sd, :ed, :cur, :a, :ch, :inf, :seats, :pk, :sub, :disc, :total, :cp, :ca, :cn, :cph, :cem, :note, :hold, :by)
            """)
        .param("id", id).param("code", code).param("c", companyId).param("cu", customerId).param("acc", accountUserId).param("tour", r.tourId()).param("dep", r.departureId()).param("room", r.roomOptionId())
        .param("title", t.title()).param("sd", dates[0]).param("ed", dates[1]).param("cur", quote.currency()).param("a", r.adults()).param("ch", r.children()).param("inf", r.infants()).param("seats", quote.seats())
        .param("pk", r.packages()).param("sub", quote.subtotal()).param("disc", quote.discount()).param("total", quote.total()).param("cp", percent).param("ca", CommissionService.amount(quote.total(), percent))
        .param("cn", r.contact().name().trim()).param("cph", Text.phone(r.contact().phone())).param("cem", Text.email(Text.blankToNull(r.contact().email()))).param("note", Text.blankToNull(r.note()))
        .param("hold", java.sql.Timestamp.from(holdExpires)).param("by", accountUserId).update();
    insertItems(id, quote);
    insertTravelers(id, r.travelers(), r.contact().name());
    inventory.hold(id, r.departureId(), quote.seats(), holdExpires, false);
    event(id, "CREATED", null, "NEW", "Rezervasiya sorğusu marketplace vasitəsilə yaradıldı", accountUserId, "Müştəri");
    commission.open(id, companyId, quote.currency(), quote.total(), percent);
    jdbc.sql("UPDATE tours SET popularity = popularity + 3 WHERE id = :t").param("t", r.tourId()).update();
    if (idempotencyKey != null && !idempotencyKey.isBlank()) jdbc.sql("UPDATE idempotency_keys SET result_id = :r WHERE scope = 'booking' AND key_hash = :h").param("r", id).param("h", Crypto.sha256(idempotencyKey.trim())).update();

    notifications.toCompanyWithEmail(companyId, "bookings.view", "booking.new", "Yeni rezervasiya sorğusu", code + " — " + t.title() + " — " + r.contact().name(), props.getUrls().getBusiness() + "/bookings/" + id);
    String link = props.getUrls().getMarketplace() + "/account";
    if (r.contact().email() != null && !r.contact().email().isBlank())
      email.queue(r.contact().email(), "AzTrip: sorğunuz qəbul edildi (" + code + ")",
          "Salam " + r.contact().name() + ",\n\n" + t.companyName() + " şirkətinə rezervasiya sorğunuz göndərildi.\nSorğu nömrəsi: " + code + "\nXidmət: " + t.title() + "\nCəmi: " + quote.total() + " " + quote.currency()
              + "\n\nBu mərhələdə ödəniş alınmayıb və rezervasiya hələ təsdiqlənməyib. Şirkət " + t.holdHours() + " saat ərzində cavab verməlidir. Yer yalnız təsdiqdən sonra sizə ayrılır.\nSorğunun vəziyyətini izləyin: " + link);
    audit.log("booking.created", "BOOKING", id, companyId, code);
    return confirmation(id);
  }

  private void insertItems(UUID bookingId, Quote quote) {
    for (QuoteLine l : quote.lines())
      jdbc.sql("INSERT INTO booking_items (id, booking_id, kind, description, quantity, unit_price, total) VALUES (:id, :b, :k, :d, :q, :u, :t)")
          .param("id", Ids.next()).param("b", bookingId).param("k", l.kind()).param("d", l.description()).param("q", l.quantity()).param("u", l.unitPrice()).param("t", l.total()).update();
    if (quote.discount().signum() > 0)
      jdbc.sql("INSERT INTO booking_items (id, booking_id, kind, description, quantity, unit_price, total) VALUES (:id, :b, 'DISCOUNT', :d, 1, :u, :t)")
          .param("id", Ids.next()).param("b", bookingId).param("d", "Endirim " + quote.discountPercent().stripTrailingZeros().toPlainString() + "%").param("u", quote.discount().negate()).param("t", quote.discount().negate()).update();
  }

  private void insertTravelers(UUID bookingId, List<TravelerInput> list, String leadName) {
    if (list == null || list.isEmpty()) {
      jdbc.sql("INSERT INTO booking_travelers (id, booking_id, full_name, passenger_type, is_lead) VALUES (:id, :b, :n, 'ADULT', true)").param("id", Ids.next()).param("b", bookingId).param("n", leadName.trim()).update();
      return;
    }
    boolean leadSet = list.stream().anyMatch(TravelerInput::lead);
    int i = 0;
    for (TravelerInput t : list) {
      String type = t.passengerType() == null ? "ADULT" : t.passengerType();
      if (!Set.of("ADULT", "CHILD", "INFANT").contains(type)) throw ApiException.invalid("travelers", "INVALID_PASSENGER_TYPE", "Səyahətçi növü yanlışdır");
      jdbc.sql("INSERT INTO booking_travelers (id, booking_id, full_name, passenger_type, birth_date, gender, citizenship, passport_number_enc, passport_expiry, is_lead) VALUES (:id, :b, :n, :t, :bd, :g, :cz, :pn, :pe, :l)")
          .param("id", Ids.next()).param("b", bookingId).param("n", t.fullName().trim()).param("t", type).param("bd", online.aztrip.common.Text.requireBirthDate("travelers", t.birthDate(), 0)).param("g", Text.blankToNull(t.gender())).param("cz", Text.blankToNull(t.citizenship()))
          .param("pn", t.passportNumber() == null || t.passportNumber().isBlank() ? null : crypto.encrypt(t.passportNumber().trim())).param("pe", t.passportExpiry()).param("l", leadSet ? t.lead() : i == 0).update();
      i++;
    }
  }

  void event(UUID bookingId, String kind, String from, String to, String body, UUID actor, String label) {
    jdbc.sql("INSERT INTO booking_events (id, booking_id, kind, from_status, to_status, body, actor_user_id, actor_label) VALUES (:id, :b, :k, :f, :t, :body, :a, :l)")
        .param("id", Ids.next()).param("b", bookingId).param("k", kind).param("f", from).param("t", to).param("body", body).param("a", actor).param("l", label).update();
  }

  private BookingConfirmation confirmation(UUID bookingId) {
    return jdbc.sql("SELECT b.code, b.status, b.service_title, b.service_date, b.currency, b.total, b.hold_expires_at, c.brand_name, c.phone, c.email FROM bookings b JOIN companies c ON c.id = b.company_id WHERE b.id = :b")
        .param("b", bookingId).query((rs, n) -> new BookingConfirmation(rs.getString(1), rs.getString(2), rs.getString(3), rs.getObject(4, LocalDate.class), rs.getString(5), rs.getBigDecimal(6),
            rs.getTimestamp(7) == null ? null : rs.getTimestamp(7).toInstant(), new CompanyContact(rs.getString(8), rs.getString(9), rs.getString(10)),
            "Sorğunuz şirkətə göndərildi. Rezervasiya şirkət təsdiqlədikdən sonra qüvvəyə minir, bu mərhələdə ödəniş alınmayıb.")).single();
  }

  // =============================== manual / internal booking ===============================
  @Transactional
  public UUID createManual(UUID companyId, ManualBookingRequest r, String forcedSource) {
    String source = forcedSource != null ? forcedSource : r.source();
    if (forcedSource == null && !MANUAL_SOURCES.contains(source)) throw ApiException.invalid("source", "INVALID_SOURCE", "Mənbə yanlışdır");
    String initial = r.initialStatus() == null ? "CONFIRMED" : r.initialStatus();
    if (!Set.of("NEW", "CONFIRMED").contains(initial)) throw ApiException.invalid("initialStatus", "INVALID_STATUS", "Başlanğıc status yanlışdır");

    UUID customerId;
    String cname, cphone, cemail;
    if (r.customerId() != null) {
      var c = jdbc.sql("SELECT full_name, phone, email FROM customers WHERE id = :i AND company_id = :c AND deleted_at IS NULL").param("i", r.customerId()).param("c", companyId)
          .query((rs, n) -> new String[] {rs.getString(1), rs.getString(2), rs.getString(3)}).optional().orElseThrow(() -> ApiException.invalid("customerId", "CUSTOMER_NOT_FOUND", "Müştəri tapılmadı"));
      customerId = r.customerId(); cname = c[0]; cphone = c[1]; cemail = c[2];
    } else if (r.contact() != null) {
      cphone = Text.requirePhone("contact.phone", r.contact().phone());
      cname = Text.name(r.contact().name()); cemail = Text.email(Text.blankToNull(r.contact().email()));
      customerId = customers.findOrCreate(companyId, cname, cphone, cemail, source, null);
    } else throw ApiException.invalid("contact", "CUSTOMER_REQUIRED", "Müştəri və ya əlaqə məlumatı göstərilməlidir");

    UUID bookingId = Ids.next();
    String title;
    String currency;
    UUID categoryId = null;
    LocalDate sd = r.serviceDate(), ed = r.serviceEndDate();
    BigDecimal subtotal, discount = r.discount() == null ? BigDecimal.ZERO : r.discount();
    Quote quote = null;
    int seats = 0;
    if (r.tourId() != null) {
      TourInfo t = tourInfo(r.tourId());
      if (!companyId.equals(t.companyId())) throw ApiException.notFound("TOUR_NOT_FOUND", "Tur tapılmadı");
      if (r.departureId() == null) throw ApiException.invalid("departureId", "DEPARTURE_REQUIRED", "Tarix seçilməlidir");
      quote = pricing.quote(r.tourId(), new QuoteRequest(r.departureId(), r.roomOptionId(), r.adults(), r.children(), r.infants(), r.packages()));
      var dates = jdbc.sql("SELECT departure_date, return_date FROM tour_departures WHERE id = :d").param("d", r.departureId()).query((rs, n) -> new LocalDate[] {rs.getObject(1, LocalDate.class), rs.getObject(2, LocalDate.class)}).single();
      title = t.title(); currency = quote.currency(); categoryId = t.categoryId(); sd = dates[0] != null ? dates[0] : r.serviceDate(); ed = dates[0] != null ? dates[1] : r.serviceEndDate(); seats = quote.seats();
      subtotal = quote.subtotal();
      discount = quote.discount().add(discount);
    } else {
      if (r.items() == null || r.items().isEmpty()) throw ApiException.invalid("items", "ITEMS_REQUIRED", "Xidmət sətirləri göstərilməlidir");
      if (r.serviceTitle() == null || r.serviceTitle().isBlank()) throw ApiException.invalid("serviceTitle", "TITLE_REQUIRED", "Xidmət adı göstərilməlidir");
      if (r.currency() == null || jdbc.sql("SELECT 1 FROM currencies WHERE code = :c AND active").param("c", r.currency()).query(Integer.class).optional().isEmpty()) throw ApiException.invalid("currency", "INVALID_CURRENCY", "Valyuta yanlışdır");
      title = r.serviceTitle().trim(); currency = r.currency();
      subtotal = r.items().stream().map(i -> i.unitPrice().multiply(BigDecimal.valueOf(i.quantity()))).reduce(BigDecimal.ZERO, BigDecimal::add);
    }
    BigDecimal total = subtotal.subtract(discount);
    if (total.signum() < 0) throw ApiException.invalid("discount", "DISCOUNT_TOO_HIGH", "Endirim cəmi məbləğdən çox ola bilməz");
    BigDecimal percent = commission.resolvePercent(companyId, categoryId, source);
    int holdHours = jdbc.sql("SELECT hold_hours FROM companies WHERE id = :c").param("c", companyId).query(Integer.class).single();
    Instant holdExpires = "NEW".equals(initial) ? Instant.now().plusSeconds(holdHours * 3600L) : null;
    UUID assignee = r.assignedMemberId() != null ? r.assignedMemberId() : CurrentUser.optional().map(p -> p.memberId()).orElse(null);
    customers.checkAssignee(companyId, assignee);
    jdbc.sql(
            """
            INSERT INTO bookings (id, code, company_id, source, status, payment_status, customer_id, tour_id, departure_id, room_option_id, service_title, service_date, service_end_date, currency, adults, children, infants,
              seats, packages, subtotal, discount, total, commission_percent, commission_amount, contact_name, contact_phone, contact_email, customer_note, internal_note, hold_expires_at, assigned_member_id,
              lead_id, quotation_id, confirmed_at, created_by)
            VALUES (:id, :code, :c, :src, :st, :ps, :cu, :tour, :dep, :room, :title, :sd, :ed, :cur, :a, :ch, :inf, :seats, :pk, :sub, :disc, :total, :cp, :ca, :cn, :cph, :cem, :cnote, :inote, :hold, :asg, :lead, :quot,
              CASE WHEN :st = 'CONFIRMED' THEN now() END, :by)
            """)
        .param("id", bookingId).param("code", nextCode()).param("c", companyId).param("src", source).param("st", initial).param("ps", total.signum() == 0 ? "PAID" : "UNPAID").param("cu", customerId)
        .param("tour", r.tourId()).param("dep", r.departureId()).param("room", r.roomOptionId()).param("title", title).param("sd", sd).param("ed", ed).param("cur", currency).param("a", r.adults()).param("ch", r.children())
        .param("inf", r.infants()).param("seats", seats).param("pk", r.packages()).param("sub", subtotal).param("disc", discount).param("total", total).param("cp", percent).param("ca", CommissionService.amount(total, percent))
        .param("cn", cname).param("cph", cphone).param("cem", cemail).param("cnote", Text.blankToNull(r.customerNote())).param("inote", Text.blankToNull(r.internalNote()))
        .param("hold", holdExpires == null ? null : java.sql.Timestamp.from(holdExpires)).param("asg", assignee).param("lead", r.leadId()).param("quot", r.quotationId()).param("by", CurrentUser.optional().map(p -> p.userId()).orElse(null)).update();
    if (quote != null) insertItems(bookingId, quote);
    else {
      for (ItemInput i : r.items())
        jdbc.sql("INSERT INTO booking_items (id, booking_id, kind, description, quantity, unit_price, total) VALUES (:id, :b, 'EXTRA', :d, :q, :u, :t)")
            .param("id", Ids.next()).param("b", bookingId).param("d", i.description().trim()).param("q", i.quantity()).param("u", i.unitPrice()).param("t", i.unitPrice().multiply(BigDecimal.valueOf(i.quantity()))).update();
      if (discount.signum() > 0)
        jdbc.sql("INSERT INTO booking_items (id, booking_id, kind, description, quantity, unit_price, total) VALUES (:id, :b, 'DISCOUNT', 'Endirim', 1, :u, :u)").param("id", Ids.next()).param("b", bookingId).param("u", discount.negate()).update();
    }
    if (quote != null && discount.compareTo(quote.discount()) > 0)
      jdbc.sql("INSERT INTO booking_items (id, booking_id, kind, description, quantity, unit_price, total) VALUES (:id, :b, 'DISCOUNT', 'Əlavə endirim', 1, :u, :u)").param("id", Ids.next()).param("b", bookingId).param("u", discount.subtract(quote.discount()).negate()).update();
    insertTravelers(bookingId, r.travelers(), cname);
    if (r.departureId() != null && seats > 0) inventory.hold(bookingId, r.departureId(), seats, holdExpires, "CONFIRMED".equals(initial));
    event(bookingId, "CREATED", null, initial, "Rezervasiya əl ilə yaradıldı (" + source + ")", CurrentUser.optional().map(p -> p.userId()).orElse(null), "Əməkdaş");
    commission.open(bookingId, companyId, currency, total, percent);
    if (r.leadId() != null) {
      int n = jdbc.sql("UPDATE leads SET status = 'WON', booking_id = :b, closed_at = now(), customer_id = COALESCE(customer_id, :cu), updated_at = now() WHERE id = :l AND company_id = :c AND booking_id IS NULL").param("b", bookingId).param("cu", customerId).param("l", r.leadId()).param("c", companyId).update();
      if (n == 0) throw ApiException.conflict("LEAD_UNAVAILABLE", "Müraciət tapılmadı və ya artıq rezervasiyaya çevrilib");
      jdbc.sql("INSERT INTO lead_activities (id, lead_id, company_id, kind, body, actor_user_id) VALUES (:id, :l, :c, 'SYSTEM', 'Rezervasiyaya çevrildi', :a)").param("id", Ids.next()).param("l", r.leadId()).param("c", companyId).param("a", CurrentUser.optional().map(p -> p.userId()).orElse(null)).update();
    }
    audit.log("booking.created_manual", "BOOKING", bookingId, companyId, source);
    if ("CONFIRMED".equals(initial)) tickets.issue(bookingId, true);
    return bookingId;
  }

  // =============================== state machine ===============================
  public static final Map<String, Set<String>> TRANSITIONS = Map.of(
      "NEW", Set.of("ACKNOWLEDGE", "CONFIRM", "REJECT", "CANCEL"),
      "PENDING_CONFIRMATION", Set.of("CONFIRM", "REJECT", "CANCEL"),
      "CONFIRMED", Set.of("START", "COMPLETE", "CANCEL"),
      "IN_PROGRESS", Set.of("COMPLETE", "CANCEL"));

  private record Locked(String status, String paymentStatus, UUID tourId, UUID departureId, Instant holdExpiresAt, String source, String contactEmail, String contactName, String code, String title, UUID customerId) {}

  private Locked lock(UUID companyId, UUID bookingId) {
    return jdbc.sql("SELECT status, payment_status, tour_id, departure_id, hold_expires_at, source, contact_email, contact_name, code, service_title, customer_id FROM bookings WHERE id = :i AND company_id = :c FOR UPDATE")
        .param("i", bookingId).param("c", companyId)
        .query((rs, n) -> new Locked(rs.getString(1), rs.getString(2), rs.getObject(3, UUID.class), rs.getObject(4, UUID.class), rs.getTimestamp(5) == null ? null : rs.getTimestamp(5).toInstant(), rs.getString(6), rs.getString(7),
            rs.getString(8), rs.getString(9), rs.getString(10), rs.getObject(11, UUID.class)))
        .optional().orElseThrow(() -> ApiException.notFound("BOOKING_NOT_FOUND", "Rezervasiya tapılmadı"));
  }

  @Transactional
  public void act(UUID companyId, UUID bookingId, String action, String reason) {
    Locked b = lock(companyId, bookingId);
    if (!TRANSITIONS.getOrDefault(b.status(), Set.of()).contains(action)) throw ApiException.conflict("INVALID_TRANSITION", "Bu statusda \"" + action + "\" əməliyyatı mümkün deyil");
    if (Set.of("REJECT", "CANCEL").contains(action) && (reason == null || reason.isBlank())) throw ApiException.invalid("reason", "REASON_REQUIRED", "Səbəb qeyd olunmalıdır");
    String to = switch (action) {
      case "ACKNOWLEDGE" -> "PENDING_CONFIRMATION";
      case "CONFIRM" -> "CONFIRMED";
      case "REJECT" -> "REJECTED";
      case "CANCEL" -> "CANCELLED";
      case "START" -> "IN_PROGRESS";
      case "COMPLETE" -> "COMPLETED";
      default -> throw ApiException.invalid("action", "INVALID_ACTION", "Əməliyyat yanlışdır");
    };
    if (action.equals("COMPLETE") && !paidInFull(bookingId))
      throw ApiException.conflict("PAYMENT_REQUIRED", "Ödəniş tam edilməyib, rezervasiyanı tamamlamaq olmaz");
    if (action.equals("CONFIRM") && b.departureId() != null) {
      if (b.holdExpiresAt() != null && b.holdExpiresAt().isBefore(Instant.now())) throw ApiException.conflict("HOLD_EXPIRED", "Cavab müddəti bitib, yeni rezervasiya yaradın");
      inventory.confirm(bookingId);
    }
    if (Set.of("REJECT", "CANCEL").contains(action)) {
      inventory.release(bookingId, action);
      commission.reverse(bookingId, action);
    }
    if (action.equals("COMPLETE")) commission.accrue(bookingId);
    jdbc.sql(
            """
            UPDATE bookings SET status = :s, updated_at = now(), version = version + 1,
              hold_expires_at = CASE WHEN :s IN ('CONFIRMED','CANCELLED','REJECTED','COMPLETED','IN_PROGRESS') THEN NULL ELSE hold_expires_at END,
              confirmed_at = CASE WHEN :s = 'CONFIRMED' THEN now() ELSE confirmed_at END,
              completed_at = CASE WHEN :s = 'COMPLETED' THEN now() ELSE completed_at END,
              cancelled_at = CASE WHEN :s IN ('CANCELLED','REJECTED') THEN now() ELSE cancelled_at END,
              cancel_reason = CASE WHEN :s IN ('CANCELLED','REJECTED') THEN :r ELSE cancel_reason END
            WHERE id = :id
            """)
        .param("s", to).param("r", reason).param("id", bookingId).update();
    recomputePayment(bookingId);
    event(bookingId, "STATUS", b.status(), to, reason, CurrentUser.userId(), "Əməkdaş");
    audit.log("booking." + action.toLowerCase(), "BOOKING", bookingId, companyId, reason);
    notifyCustomerOfStatus(bookingId, b, to, reason);
    if (to.equals("CONFIRMED")) tickets.issue(bookingId, true);
    if (Set.of("CANCELLED", "REJECTED").contains(to)) tickets.voidAll(bookingId);
  }

  private boolean paidInFull(UUID bookingId) {
    return jdbc.sql("SELECT total <= paid_amount - refunded_amount FROM bookings WHERE id = :b").param("b", bookingId).query(Boolean.class).single();
  }

  private void notifyInAccount(UUID bookingId, String status, String text) {
    String title = switch (status) {
      case "CONFIRMED" -> "Rezervasiyanız təsdiqləndi";
      case "REJECTED" -> "Şirkət sorğunuzu rədd etdi";
      case "CANCELLED" -> "Rezervasiyanız ləğv edildi";
      case "COMPLETED" -> "Səyahətiniz tamamlandı";
      case "EXPIRED" -> "Sorğunun cavab müddəti bitdi";
      default -> null;
    };
    if (title == null) return;
    jdbc.sql("SELECT account_user_id FROM bookings WHERE id = :b AND account_user_id IS NOT NULL").param("b", bookingId).query(UUID.class).optional()
        .ifPresent(user -> notifications.toUser(user, null, "booking." + status.toLowerCase(), title, text, "/account/bookings/" + bookingId));
  }

  private void notifyCustomerOfStatus(UUID bookingId, Locked b, String to, String reason) {
    boolean explained = reason != null && !reason.isBlank() && Set.of("REJECTED", "CANCELLED").contains(to);
    notifyInAccount(bookingId, to, b.code() + " — " + b.title() + (explained ? ". Səbəb: " + reason.trim() : ""));
    if (b.contactEmail() == null) return;
    String link = props.getUrls().getMarketplace() + "/account";
    String subject = switch (to) {
      case "CONFIRMED" -> "AzTrip: rezervasiyanız təsdiqləndi (" + b.code() + ")";
      case "REJECTED" -> "AzTrip: rezervasiya sorğusu qəbul edilmədi (" + b.code() + ")";
      case "CANCELLED" -> "AzTrip: rezervasiya ləğv edildi (" + b.code() + ")";
      case "COMPLETED" -> "AzTrip: səyahətiniz tamamlandı (" + b.code() + ")";
      default -> null;
    };
    if (subject == null) return;
    email.queue(b.contactEmail(), subject, "Salam " + b.contactName() + ",\n\n" + b.title() + " üzrə rezervasiyanın yeni vəziyyəti: " + to + (reason == null || reason.isBlank() ? "" : "\nSəbəb: " + reason) + "\n\nƏtraflı: " + link);
  }

  /** Called by the expiry job inside its own transaction: releases the seats and closes the request. */
  @Transactional
  public void expireHold(UUID bookingId) {
    var b = jdbc.sql("SELECT company_id, status, code, service_title, contact_email, contact_name FROM bookings WHERE id = :b AND status IN ('NEW','PENDING_CONFIRMATION') AND hold_expires_at < now() FOR UPDATE SKIP LOCKED").param("b", bookingId)
        .query((rs, n) -> new Object[] {rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6)}).optional().orElse(null);
    if (b == null) return;
    inventory.release(bookingId, "EXPIRED");
    commission.reverse(bookingId, "EXPIRED");
    jdbc.sql("UPDATE bookings SET status = 'EXPIRED', hold_expires_at = NULL, updated_at = now(), version = version + 1 WHERE id = :b").param("b", bookingId).update();
    recomputePayment(bookingId);
    event(bookingId, "STATUS", (String) b[1], "EXPIRED", "Təsdiq müddəti bitdi", null, "Sistem");
    notifyInAccount(bookingId, "EXPIRED", b[2] + " — " + b[3]);
    notifications.toCompany((UUID) b[0], "bookings.view", "booking.expired", "Rezervasiya sorğusunun müddəti bitdi", b[2] + " — " + b[3], "/bookings/" + bookingId);
    if (b[4] != null) email.queue((String) b[4], "AzTrip: rezervasiya sorğusu bağlandı (" + b[2] + ")", "Salam " + b[5] + ",\n\n" + b[3] + " üzrə sorğunuz şirkət tərəfindən vaxtında təsdiqlənmədiyi üçün bağlandı. Yenidən sorğu göndərə və ya başqa təklifə baxa bilərsiniz.");
    audit.log("booking.expired", "BOOKING", bookingId, (UUID) b[0], null);
  }

  // =============================== payments ===============================
  @Transactional
  public UUID recordPayment(UUID companyId, UUID bookingId, PaymentRequest r) {
    if (!METHODS.contains(r.method())) throw ApiException.invalid("method", "INVALID_METHOD", "Ödəniş üsulu yanlışdır");
    var b = jdbc.sql("SELECT status, total, paid_amount, refunded_amount, currency FROM bookings WHERE id = :i AND company_id = :c FOR UPDATE").param("i", bookingId).param("c", companyId)
        .query((rs, n) -> new Object[] {rs.getString(1), rs.getBigDecimal(2), rs.getBigDecimal(3), rs.getBigDecimal(4), rs.getString(5)}).optional().orElseThrow(() -> ApiException.notFound("BOOKING_NOT_FOUND", "Rezervasiya tapılmadı"));
    if (DEAD.contains((String) b[0])) throw ApiException.conflict("BOOKING_CLOSED", "Ləğv edilmiş və ya bitmiş rezervasiyaya ödəniş qeyd olunmur");
    BigDecimal outstanding = ((BigDecimal) b[1]).subtract(((BigDecimal) b[2]).subtract((BigDecimal) b[3]));
    if (r.amount().compareTo(outstanding) > 0) throw ApiException.invalid("amount", "OVERPAYMENT", "Məbləğ qalıq borcdan çoxdur (" + outstanding + " " + b[4] + ")");
    UUID id = Ids.next();
    Instant paidAt = r.paidAt() == null ? Instant.now() : r.paidAt();
    if (paidAt.isAfter(Instant.now().plusSeconds(86400))) throw ApiException.invalid("paidAt", "FUTURE_DATE", "Ödəniş tarixi gələcəkdə ola bilməz");
    jdbc.sql("INSERT INTO payments (id, company_id, booking_id, amount, currency, method, paid_at, reference, note, recorded_by) VALUES (:id, :c, :b, :a, :cur, :m, :pa, :ref, :n, :by)")
        .param("id", id).param("c", companyId).param("b", bookingId).param("a", r.amount()).param("cur", b[4]).param("m", r.method()).param("pa", java.sql.Timestamp.from(paidAt)).param("ref", Text.blankToNull(r.reference()))
        .param("n", Text.blankToNull(r.note())).param("by", CurrentUser.userId()).update();
    jdbc.sql("UPDATE bookings SET paid_amount = paid_amount + :a, updated_at = now() WHERE id = :b").param("a", r.amount()).param("b", bookingId).update();
    recomputePayment(bookingId);
    event(bookingId, "PAYMENT", null, null, r.amount() + " " + b[4] + " (" + r.method() + ")", CurrentUser.userId(), "Əməkdaş");
    audit.log("payment.recorded", "PAYMENT", id, companyId, bookingId + ":" + r.amount());
    return id;
  }

  @Transactional
  public void voidPayment(UUID companyId, UUID bookingId, UUID paymentId, String reason) {
    var b = jdbc.sql("SELECT paid_amount, refunded_amount FROM bookings WHERE id = :i AND company_id = :c FOR UPDATE").param("i", bookingId).param("c", companyId)
        .query((rs, n) -> new BigDecimal[] {rs.getBigDecimal(1), rs.getBigDecimal(2)}).optional().orElseThrow(() -> ApiException.notFound("BOOKING_NOT_FOUND", "Rezervasiya tapılmadı"));
    BigDecimal amount = jdbc.sql("SELECT amount FROM payments WHERE id = :p AND booking_id = :b AND company_id = :c AND voided_at IS NULL").param("p", paymentId).param("b", bookingId).param("c", companyId).query(BigDecimal.class).optional()
        .orElseThrow(() -> ApiException.notFound("PAYMENT_NOT_FOUND", "Ödəniş tapılmadı"));
    if (b[0].subtract(amount).compareTo(b[1]) < 0) throw ApiException.conflict("PAYMENT_REFUNDED", "Qaytarma qeydləri olan ödənişi ləğv etmək olmaz");
    jdbc.sql("UPDATE payments SET voided_at = now(), voided_by = :u, void_reason = :r WHERE id = :p").param("u", CurrentUser.userId()).param("r", reason).param("p", paymentId).update();
    jdbc.sql("UPDATE bookings SET paid_amount = paid_amount - :a, updated_at = now() WHERE id = :b").param("a", amount).param("b", bookingId).update();
    recomputePayment(bookingId);
    event(bookingId, "PAYMENT", null, null, "Ödəniş ləğv edildi: " + amount + " (" + reason + ")", CurrentUser.userId(), "Əməkdaş");
    audit.log("payment.voided", "PAYMENT", paymentId, companyId, reason);
  }

  @Transactional
  public UUID requestRefund(UUID companyId, UUID bookingId, RefundRequest r) {
    var b = jdbc.sql("SELECT paid_amount, refunded_amount, currency FROM bookings WHERE id = :i AND company_id = :c FOR UPDATE").param("i", bookingId).param("c", companyId)
        .query((rs, n) -> new Object[] {rs.getBigDecimal(1), rs.getBigDecimal(2), rs.getString(3)}).optional().orElseThrow(() -> ApiException.notFound("BOOKING_NOT_FOUND", "Rezervasiya tapılmadı"));
    BigDecimal pending = jdbc.sql("SELECT COALESCE(sum(amount), 0) FROM refunds WHERE booking_id = :b AND status = 'PENDING'").param("b", bookingId).query(BigDecimal.class).single();
    BigDecimal refundable = ((BigDecimal) b[0]).subtract((BigDecimal) b[1]).subtract(pending);
    if (r.amount().compareTo(refundable) > 0) throw ApiException.invalid("amount", "REFUND_TOO_HIGH", "Qaytarıla bilən məbləğ: " + refundable + " " + b[2]);
    UUID id = Ids.next();
    jdbc.sql("INSERT INTO refunds (id, company_id, booking_id, amount, currency, reason, recorded_by) VALUES (:id, :c, :b, :a, :cur, :r, :u)")
        .param("id", id).param("c", companyId).param("b", bookingId).param("a", r.amount()).param("cur", b[2]).param("r", r.reason()).param("u", CurrentUser.userId()).update();
    recomputePayment(bookingId);
    event(bookingId, "REFUND", null, null, "Qaytarma sorğusu: " + r.amount() + " " + b[2] + " (" + r.reason() + ")", CurrentUser.userId(), "Əməkdaş");
    audit.log("refund.requested", "REFUND", id, companyId, bookingId + ":" + r.amount());
    return id;
  }

  @Transactional
  public void completeRefund(UUID companyId, UUID bookingId, UUID refundId, CompleteRefundRequest r) {
    if (!METHODS.contains(r.method())) throw ApiException.invalid("method", "INVALID_METHOD", "Ödəniş üsulu yanlışdır");
    jdbc.sql("SELECT 1 FROM bookings WHERE id = :i AND company_id = :c FOR UPDATE").param("i", bookingId).param("c", companyId).query(Integer.class).optional().orElseThrow(() -> ApiException.notFound("BOOKING_NOT_FOUND", "Rezervasiya tapılmadı"));
    BigDecimal amount = jdbc.sql("SELECT amount FROM refunds WHERE id = :r AND booking_id = :b AND company_id = :c AND status = 'PENDING'").param("r", refundId).param("b", bookingId).param("c", companyId).query(BigDecimal.class).optional()
        .orElseThrow(() -> ApiException.notFound("REFUND_NOT_FOUND", "Qaytarma tapılmadı və ya artıq tamamlanıb"));
    jdbc.sql("UPDATE refunds SET status = 'COMPLETED', method = :m, refunded_at = :t WHERE id = :r").param("m", r.method()).param("t", java.sql.Timestamp.from(r.refundedAt() == null ? Instant.now() : r.refundedAt())).param("r", refundId).update();
    jdbc.sql("UPDATE bookings SET refunded_amount = refunded_amount + :a, updated_at = now() WHERE id = :b").param("a", amount).param("b", bookingId).update();
    BigDecimal totalRefunded = jdbc.sql("SELECT refunded_amount FROM bookings WHERE id = :b").param("b", bookingId).query(BigDecimal.class).single();
    commission.adjustForRefund(bookingId, totalRefunded);
    recomputePayment(bookingId);
    event(bookingId, "REFUND", null, null, "Qaytarma tamamlandı: " + amount, CurrentUser.userId(), "Əməkdaş");
    audit.log("refund.completed", "REFUND", refundId, companyId, bookingId + ":" + amount);
  }

  @Transactional
  public void cancelRefund(UUID companyId, UUID bookingId, UUID refundId) {
    int n = jdbc.sql("UPDATE refunds SET status = 'CANCELLED' WHERE id = :r AND booking_id = :b AND company_id = :c AND status = 'PENDING'").param("r", refundId).param("b", bookingId).param("c", companyId).update();
    if (n == 0) throw ApiException.notFound("REFUND_NOT_FOUND", "Qaytarma tapılmadı və ya artıq tamamlanıb");
    recomputePayment(bookingId);
    audit.log("refund.cancelled", "REFUND", refundId, companyId, null);
  }

  /** Payment status is always derived from the money records, never set by hand. */
  void recomputePayment(UUID bookingId) {
    var b = jdbc.sql("SELECT status, total, paid_amount, refunded_amount FROM bookings WHERE id = :b").param("b", bookingId)
        .query((rs, n) -> new Object[] {rs.getString(1), rs.getBigDecimal(2), rs.getBigDecimal(3), rs.getBigDecimal(4)}).single();
    boolean pending = jdbc.sql("SELECT EXISTS (SELECT 1 FROM refunds WHERE booking_id = :b AND status = 'PENDING')").param("b", bookingId).query(Boolean.class).single();
    BigDecimal total = (BigDecimal) b[1], paid = (BigDecimal) b[2], refunded = (BigDecimal) b[3], net = paid.subtract(refunded);
    boolean dead = DEAD.contains((String) b[0]);
    String status;
    if (pending) status = "REFUND_PENDING";
    else if (refunded.signum() > 0) status = net.signum() <= 0 ? "REFUNDED" : dead ? "REFUND_PENDING" : "PARTIALLY_REFUNDED";
    else if (dead && net.signum() > 0) status = "REFUND_PENDING";
    else if (total.signum() == 0 || net.compareTo(total) >= 0) status = "PAID";
    else if (net.signum() > 0) status = "PARTIALLY_PAID";
    else status = "UNPAID";
    jdbc.sql("UPDATE bookings SET payment_status = :s WHERE id = :b").param("s", status).param("b", bookingId).update();
  }

  // =============================== travelers, notes, documents, updates ===============================
  @Transactional
  public void replaceTravelers(UUID companyId, UUID bookingId, List<TravelerInput> list) {
    lock(companyId, bookingId);
    jdbc.sql("DELETE FROM booking_travelers WHERE booking_id = :b").param("b", bookingId).update();
    String lead = jdbc.sql("SELECT contact_name FROM bookings WHERE id = :b").param("b", bookingId).query(String.class).single();
    insertTravelers(bookingId, list, lead);
    event(bookingId, "TRAVELERS", null, null, "Səyahətçi məlumatları yeniləndi (" + (list == null ? 0 : list.size()) + ")", CurrentUser.userId(), "Əməkdaş");
    audit.log("booking.travelers_updated", "BOOKING", bookingId, companyId, null);
  }

  /** Full passport numbers are never in list responses; reading one is a deliberate, audited action. */
  @Transactional
  public String revealPassport(UUID companyId, UUID bookingId, UUID travelerId) {
    String enc = jdbc.sql("SELECT t.passport_number_enc FROM booking_travelers t JOIN bookings b ON b.id = t.booking_id WHERE t.id = :t AND b.id = :b AND b.company_id = :c")
        .param("t", travelerId).param("b", bookingId).param("c", companyId).query(String.class).optional().orElseThrow(() -> ApiException.notFound("TRAVELER_NOT_FOUND", "Səyahətçi tapılmadı"));
    audit.log("booking.passport_viewed", "BOOKING", bookingId, companyId, travelerId.toString());
    return crypto.decrypt(enc);
  }

  @Transactional
  public void addNote(UUID companyId, UUID bookingId, String body) {
    lock(companyId, bookingId);
    event(bookingId, "NOTE", null, null, body.trim(), CurrentUser.userId(), "Əməkdaş");
  }

  @Transactional
  public void update(UUID companyId, UUID bookingId, UpdateBookingRequest r) {
    lock(companyId, bookingId);
    customers.checkAssignee(companyId, r.assignedMemberId());
    jdbc.sql(
            """
            UPDATE bookings SET customer_note = COALESCE(:cn, customer_note), internal_note = COALESCE(:in, internal_note), assigned_member_id = COALESCE(:a, assigned_member_id),
              contact_name = COALESCE(:n, contact_name), contact_phone = COALESCE(:p, contact_phone), contact_email = COALESCE(:e, contact_email), updated_at = now(), version = version + 1
            WHERE id = :b AND company_id = :c
            """)
        .param("cn", Text.blankToNull(r.customerNote())).param("in", Text.blankToNull(r.internalNote())).param("a", r.assignedMemberId()).param("n", Text.blankToNull(r.contactName()))
        .param("p", Text.phone(r.contactPhone())).param("e", Text.email(Text.blankToNull(r.contactEmail()))).param("b", bookingId).param("c", companyId).update();
    if (r.assignedMemberId() != null) event(bookingId, "ASSIGNMENT", null, null, "Məsul əməkdaş dəyişdi", CurrentUser.userId(), "Əməkdaş");
    audit.log("booking.updated", "BOOKING", bookingId, companyId, null);
  }

  @Transactional
  public void addDocument(UUID companyId, UUID bookingId, DocumentRequest r) {
    lock(companyId, bookingId);
    String kind = r.kind() == null ? "OTHER" : r.kind();
    if (!Set.of("CONTRACT", "TICKET", "VOUCHER", "VISA", "INSURANCE", "INVOICE", "OTHER").contains(kind)) throw ApiException.invalid("kind", "INVALID_KIND", "Sənəd növü yanlışdır");
    boolean ok = jdbc.sql("SELECT 1 FROM file_assets WHERE id = :f AND owner_company_id = :c AND deleted_at IS NULL").param("f", r.fileId()).param("c", companyId).query(Integer.class).optional().isPresent();
    if (!ok) throw ApiException.invalid("fileId", "FILE_NOT_FOUND", "Fayl tapılmadı");
    jdbc.sql("INSERT INTO booking_documents (id, booking_id, file_id, kind, note, created_by) VALUES (:id, :b, :f, :k, :n, :u)").param("id", Ids.next()).param("b", bookingId).param("f", r.fileId()).param("k", kind)
        .param("n", Text.blankToNull(r.note())).param("u", CurrentUser.userId()).update();
    event(bookingId, "DOCUMENT", null, null, "Sənəd əlavə edildi (" + kind + ")", CurrentUser.userId(), "Əməkdaş");
  }

  @Transactional
  public void deleteDocument(UUID companyId, UUID bookingId, UUID documentId) {
    lock(companyId, bookingId);
    int n = jdbc.sql("DELETE FROM booking_documents WHERE id = :d AND booking_id = :b").param("d", documentId).param("b", bookingId).update();
    if (n == 0) throw ApiException.notFound("DOCUMENT_NOT_FOUND", "Sənəd tapılmadı");
  }

  // =============================== customer side ===============================
  /**
   * A request the company has not confirmed yet is the customer's to withdraw, so it is cancelled at once. A confirmed booking
   * is only asked about: the company decides, by its cancellation terms. Returns "cancelled" or "requested".
   */
  @Transactional
  public String requestCancellation(UUID bookingId, String reason) {
    var b = jdbc.sql("SELECT company_id, code, service_title, status FROM bookings WHERE id = :b FOR UPDATE").param("b", bookingId)
        .query((rs, n) -> new Object[] {rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4)}).single();
    if (!OPEN.contains((String) b[3])) throw ApiException.conflict("BOOKING_CLOSED", "Bu rezervasiya artıq bağlanıb");
    if (Set.of("NEW", "PENDING_CONFIRMATION").contains((String) b[3])) {
      withdraw(bookingId, (UUID) b[0], (String) b[1], (String) b[2], (String) b[3], reason);
      return "cancelled";
    }
    boolean already = jdbc.sql("SELECT EXISTS (SELECT 1 FROM booking_events WHERE booking_id = :b AND body LIKE 'LƏĞV SORĞUSU%')").param("b", bookingId).query(Boolean.class).single();
    if (already) throw ApiException.conflict("ALREADY_REQUESTED", "Ləğv sorğusu artıq göndərilib");
    event(bookingId, "SYSTEM", null, null, "LƏĞV SORĞUSU: " + (reason == null || reason.isBlank() ? "səbəb göstərilməyib" : reason.trim()), CurrentUser.optional().map(p -> p.userId()).orElse(null), "Müştəri");
    notifications.toCompanyWithEmail((UUID) b[0], "bookings.view", "booking.cancel_requested", "Müştəri ləğv sorğusu göndərdi", b[1] + " — " + b[2], props.getUrls().getBusiness() + "/bookings/" + bookingId);
    audit.log("booking.cancel_requested", "BOOKING", bookingId, (UUID) b[0], reason);
    return "requested";
  }

  private void withdraw(UUID bookingId, UUID companyId, String code, String title, String from, String reason) {
    String why = reason == null || reason.isBlank() ? "Müştəri sorğunu ləğv etdi" : "Müştəri sorğunu ləğv etdi: " + reason.trim();
    inventory.release(bookingId, "CANCEL");
    commission.reverse(bookingId, "CANCEL");
    jdbc.sql("UPDATE bookings SET status = 'CANCELLED', hold_expires_at = NULL, cancelled_at = now(), cancel_reason = :r, updated_at = now(), version = version + 1 WHERE id = :b")
        .param("r", why).param("b", bookingId).update();
    recomputePayment(bookingId);
    event(bookingId, "STATUS", from, "CANCELLED", why, CurrentUser.optional().map(p -> p.userId()).orElse(null), "Müştəri");
    notifications.toCompanyWithEmail(companyId, "bookings.view", "booking.cancelled_by_customer", "Müştəri rezervasiya sorğusunu ləğv etdi", code + " — " + title, props.getUrls().getBusiness() + "/bookings/" + bookingId);
    audit.log("booking.cancelled_by_customer", "BOOKING", bookingId, companyId, reason);
  }

  @Transactional
  public void claim(UUID userId, String code, String contact) {
    UUID id = findByCodeAndContact(code, contact);
    int n = jdbc.sql("UPDATE bookings SET account_user_id = :u WHERE id = :b AND account_user_id IS NULL").param("u", userId).param("b", id).update();
    if (n == 0) {
      boolean mine = jdbc.sql("SELECT account_user_id = :u FROM bookings WHERE id = :b").param("u", userId).param("b", id).query(Boolean.class).single();
      if (!mine) throw ApiException.conflict("ALREADY_CLAIMED", "Bu rezervasiya başqa hesaba bağlıdır");
    }
    audit.log("booking.claimed", "BOOKING", id, null, code);
  }

  /** Code plus the phone or e-mail used when booking. Unknown code and wrong contact are indistinguishable. */
  public UUID findByCodeAndContact(String code, String contact) {
    String c = contact.trim();
    String phone = Text.phone(c);
    String mail = Text.email(c);
    return jdbc.sql(
            "SELECT id FROM bookings WHERE code = :code AND ((contact_phone IS NOT NULL AND contact_phone = :phone) OR (contact_email IS NOT NULL AND lower(contact_email) = :mail))")
        .param("code", code.trim().toUpperCase()).param("phone", c.contains("@") ? "-" : phone == null ? "-" : phone).param("mail", c.contains("@") ? mail : "-").query(UUID.class).optional()
        .orElseThrow(() -> ApiException.notFound("BOOKING_NOT_FOUND", "Rezervasiya tapılmadı, nömrəni və əlaqə məlumatını yoxlayın"));
  }
}
