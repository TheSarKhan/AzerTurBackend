package online.aztrip.quotation;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;
import lombok.RequiredArgsConstructor;
import online.aztrip.audit.AuditService;
import online.aztrip.booking.BookingDtos.ItemInput;
import online.aztrip.booking.BookingDtos.ManualBookingRequest;
import online.aztrip.booking.BookingService;
import online.aztrip.common.*;
import online.aztrip.crm.CustomerService;
import online.aztrip.notification.EmailService;
import online.aztrip.notification.NotificationService;
import online.aztrip.quotation.QuotationDtos.*;
import online.aztrip.security.CurrentUser;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class QuotationService {
  private final JdbcClient jdbc;
  private final CustomerService customers;
  private final BookingService bookings;
  private final AuditService audit;
  private final NotificationService notifications;
  private final EmailService email;
  private final AppProperties props;
  private final QuotationPdfService pdf;

  // ---------------- drafting ----------------
  @Transactional
  public QuotationView create(UUID companyId, QuotationRequest r) {
    UUID customerId = resolveCustomer(companyId, r);
    checkCurrency(r.currency());
    UUID id = Ids.next();
    String code = jdbc.sql("SELECT 'Q-' || to_char(now(), 'YYYY') || '-' || nextval('quotation_code_seq')").query(String.class).single();
    int days = Integer.parseInt(jdbc.sql("SELECT value FROM system_config WHERE key = 'quotation.default_validity_days'").query(String.class).optional().orElse("7"));
    jdbc.sql("INSERT INTO quotations (id, code, company_id, customer_id, lead_id, title, currency, notes, terms, valid_until, created_by) VALUES (:id, :code, :c, :cu, :l, :t, :cur, :n, :te, :v, :by)")
        .param("id", id).param("code", code).param("c", companyId).param("cu", customerId).param("l", r.leadId()).param("t", r.title().trim()).param("cur", r.currency()).param("n", Text.blankToNull(r.notes()))
        .param("te", Text.blankToNull(r.terms())).param("v", r.validUntil() != null ? r.validUntil() : LocalDate.now().plusDays(days)).param("by", CurrentUser.userId()).update();
    saveOptions(companyId, id, r.options());
    audit.log("quotation.created", "QUOTATION", id, companyId, code);
    return view(companyId, id);
  }

  private UUID resolveCustomer(UUID companyId, QuotationRequest r) {
    UUID customerId = r.customerId();
    if (customerId == null && r.leadId() != null)
      customerId = jdbc.sql("SELECT customer_id FROM leads WHERE id = :l AND company_id = :c").param("l", r.leadId()).param("c", companyId).query(UUID.class).optional().orElse(null);
    if (customerId == null) throw ApiException.invalid("customerId", "CUSTOMER_REQUIRED", "Müştəri seçilməlidir");
    customers.overview(companyId, customerId);
    if (r.leadId() != null && jdbc.sql("SELECT 1 FROM leads WHERE id = :l AND company_id = :c").param("l", r.leadId()).param("c", companyId).query(Integer.class).optional().isEmpty())
      throw ApiException.invalid("leadId", "LEAD_NOT_FOUND", "Müraciət tapılmadı");
    return customerId;
  }

  private void checkCurrency(String code) {
    if (jdbc.sql("SELECT 1 FROM currencies WHERE code = :c AND active").param("c", code).query(Integer.class).optional().isEmpty()) throw ApiException.invalid("currency", "INVALID_CURRENCY", "Valyuta yanlışdır");
  }

  private void saveOptions(UUID companyId, UUID quotationId, List<OptionRequest> options) {
    jdbc.sql("DELETE FROM quotation_options WHERE quotation_id = :q").param("q", quotationId).update();
    int pos = 0;
    boolean recommendedSeen = false;
    for (OptionRequest o : options) {
      if (o.tourId() != null && jdbc.sql("SELECT 1 FROM tours WHERE id = :t AND company_id = :c").param("t", o.tourId()).param("c", companyId).query(Integer.class).optional().isEmpty())
        throw ApiException.invalid("options", "TOUR_NOT_FOUND", "Tur tapılmadı");
      UUID oid = Ids.next();
      BigDecimal total = o.items().stream().map(i -> i.unitPrice().multiply(BigDecimal.valueOf(i.quantity()))).reduce(BigDecimal.ZERO, BigDecimal::add);
      boolean rec = o.recommended() && !recommendedSeen;
      recommendedSeen |= rec;
      jdbc.sql("INSERT INTO quotation_options (id, quotation_id, position, title, description, duration, tour_id, start_date, end_date, travelers, recommended, total, inclusions) VALUES (:id, :q, :p, :t, :d, :du, :tour, :s, :e, :tr, :r, :tot, :inc)")
          .param("id", oid).param("q", quotationId).param("p", pos++).param("t", o.title().trim()).param("d", Text.blankToNull(o.description())).param("du", Text.blankToNull(o.duration())).param("tour", o.tourId())
          .param("s", o.startDate()).param("e", o.endDate()).param("tr", o.travelers()).param("r", rec).param("tot", total).param("inc", joinInclusions(o.inclusions())).update();
      int ip = 0;
      for (ItemRequest i : o.items())
        jdbc.sql("INSERT INTO quotation_items (id, option_id, position, description, quantity, unit_price, total) VALUES (:id, :o, :p, :d, :q, :u, :t)")
            .param("id", Ids.next()).param("o", oid).param("p", ip++).param("d", i.description().trim()).param("q", i.quantity()).param("u", i.unitPrice()).param("t", i.unitPrice().multiply(BigDecimal.valueOf(i.quantity()))).update();
    }
  }

  private static String joinInclusions(List<String> list) {
    if (list == null) return null;
    var unique = new java.util.LinkedHashMap<String, String>(); // case-insensitive, first spelling wins
    for (String x : list) {
      String t = x == null ? "" : x.replaceAll("\\s+", " ").trim();
      if (!t.isEmpty()) unique.putIfAbsent(t.toLowerCase(java.util.Locale.ROOT), t);
    }
    return unique.isEmpty() ? null : String.join("\n", unique.values());
  }

  private static List<String> splitInclusions(String stored) {
    return stored == null || stored.isBlank() ? List.of() : List.of(stored.split("\\n"));
  }

  private String statusOf(UUID companyId, UUID id) {
    return jdbc.sql("SELECT status FROM quotations WHERE id = :i AND company_id = :c FOR UPDATE").param("i", id).param("c", companyId).query(String.class).optional()
        .orElseThrow(() -> ApiException.notFound("QUOTATION_NOT_FOUND", "Təklif tapılmadı"));
  }

  @Transactional
  public QuotationView update(UUID companyId, UUID id, QuotationRequest r) {
    if (!"DRAFT".equals(statusOf(companyId, id))) throw ApiException.conflict("QUOTATION_LOCKED", "Göndərilmiş təklifi redaktə etmək üçün əvvəlcə geri çəkin");
    checkCurrency(r.currency());
    jdbc.sql("UPDATE quotations SET title = :t, currency = :cur, notes = :n, terms = :te, valid_until = COALESCE(:v, valid_until), updated_at = now(), version = version + 1 WHERE id = :id AND company_id = :c")
        .param("t", r.title().trim()).param("cur", r.currency()).param("n", Text.blankToNull(r.notes())).param("te", Text.blankToNull(r.terms())).param("v", r.validUntil()).param("id", id).param("c", companyId).update();
    saveOptions(companyId, id, r.options());
    audit.log("quotation.updated", "QUOTATION", id, companyId, null);
    return view(companyId, id);
  }

  @Transactional
  public void delete(UUID companyId, UUID id) {
    if (!"DRAFT".equals(statusOf(companyId, id))) throw ApiException.conflict("QUOTATION_LOCKED", "Yalnız qaralama silinə bilər");
    jdbc.sql("DELETE FROM quotations WHERE id = :i AND company_id = :c").param("i", id).param("c", companyId).update();
    audit.log("quotation.deleted", "QUOTATION", id, companyId, null);
  }

  @Transactional
  public QuotationView duplicate(UUID companyId, UUID id) {
    QuotationView q = view(companyId, id);
    List<OptionRequest> options = q.options().stream().map(o -> new OptionRequest(o.title(), o.description(), o.duration(), o.tourId(), o.startDate(), o.endDate(), o.travelers(), o.recommended(), o.inclusions(),
        o.items().stream().map(i -> new ItemRequest(i.description(), i.quantity(), i.unitPrice())).toList())).toList();
    return create(companyId, new QuotationRequest(q.title() + " (kopya)", q.customerId(), q.leadId(), q.currency(), q.notes(), q.terms(), null, options));
  }

  // ---------------- sending and the public link ----------------
  @Transactional
  public SendResult send(UUID companyId, UUID id) {
    String status = statusOf(companyId, id);
    if (!Set.of("DRAFT", "EXPIRED").contains(status)) throw ApiException.conflict("INVALID_STATUS", "Təklif bu statusda göndərilə bilməz");
    var info = jdbc.sql("SELECT valid_until, (SELECT count(*) FROM quotation_options o WHERE o.quotation_id = q.id) FROM quotations q WHERE id = :i").param("i", id)
        .query((rs, n) -> new Object[] {rs.getObject(1, LocalDate.class), rs.getInt(2)}).single();
    if ((int) info[1] == 0) throw ApiException.invalid("options", "OPTIONS_REQUIRED", "Ən azı bir variant olmalıdır");
    LocalDate until = (LocalDate) info[0];
    if (until == null || until.isBefore(LocalDate.now())) {
      int days = Integer.parseInt(jdbc.sql("SELECT value FROM system_config WHERE key = 'quotation.default_validity_days'").query(String.class).optional().orElse("7"));
      until = LocalDate.now().plusDays(days);
    }
    String token = Crypto.randomToken(32);
    jdbc.sql("UPDATE quotations SET status = 'SENT', token_hash = :h, sent_at = now(), valid_until = :v, viewed_at = NULL, decided_at = NULL, decision_note = NULL, selected_option_id = NULL, updated_at = now(), version = version + 1 WHERE id = :id")
        .param("h", Crypto.sha256(token)).param("v", until).param("id", id).update();
    var leadId = jdbc.sql("SELECT lead_id FROM quotations WHERE id = :i").param("i", id).query(UUID.class).optional().orElse(null);
    if (leadId != null) {
      jdbc.sql("UPDATE leads SET status = 'OFFER_SENT', updated_at = now() WHERE id = :l AND company_id = :c AND status IN ('NEW','CONTACTED','REQUIREMENTS_DEFINED')").param("l", leadId).param("c", companyId).update();
      jdbc.sql("INSERT INTO lead_activities (id, lead_id, company_id, kind, body, actor_user_id) VALUES (:id, :l, :c, 'QUOTATION', 'Təklif göndərildi', :a)").param("id", Ids.next()).param("l", leadId).param("c", companyId).param("a", CurrentUser.userId()).update();
    }
    String url = props.getUrls().getMarketplace() + "/offers/" + token;
    var c = jdbc.sql("SELECT cu.email, cu.full_name, co.brand_name, q.title FROM quotations q JOIN customers cu ON cu.id = q.customer_id JOIN companies co ON co.id = q.company_id WHERE q.id = :i").param("i", id)
        .query((rs, n) -> new String[] {rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4)}).single();
    email.queue(c[0], c[2] + ": sizin üçün təklif — " + c[3], "Salam " + c[1] + ",\n\n" + c[2] + " sizin üçün səyahət təklifi hazırladı. Variantlara baxmaq və cavab vermək üçün keçid:\n" + url
        + "\n\nTəklifin qəbulu ödəniş və ya avtomatik rezervasiya demək deyil; şirkət sizinlə əlaqə saxlayacaq.\nTəklif " + until + " tarixinədək etibarlıdır.");
    audit.log("quotation.sent", "QUOTATION", id, companyId, null);
    return new SendResult(view(companyId, id), url);
  }

  @Transactional
  public QuotationView withdraw(UUID companyId, UUID id) {
    String status = statusOf(companyId, id);
    if (!Set.of("SENT", "VIEWED").contains(status)) throw ApiException.conflict("INVALID_STATUS", "Yalnız göndərilmiş təklif geri çəkilə bilər");
    jdbc.sql("UPDATE quotations SET status = 'DRAFT', token_hash = NULL, updated_at = now() WHERE id = :id").param("id", id).update();
    audit.log("quotation.withdrawn", "QUOTATION", id, companyId, null);
    return view(companyId, id);
  }

  /**
   * The public link is stored only as a hash, so it can be shown once, at send time. When the company needs it again
   * (to paste into WhatsApp, say) a new link is issued; the previous one stops working.
   */
  @Transactional
  public SendResult relink(UUID companyId, UUID id) {
    String status = statusOf(companyId, id);
    if (!Set.of("SENT", "VIEWED", "ACCEPTED", "REJECTED", "CONVERTED").contains(status)) throw ApiException.conflict("INVALID_STATUS", "Təklif bu statusda göndərilməyib");
    String token = Crypto.randomToken(32);
    jdbc.sql("UPDATE quotations SET token_hash = :h, updated_at = now() WHERE id = :id").param("h", Crypto.sha256(token)).param("id", id).update();
    audit.log("quotation.relinked", "QUOTATION", id, companyId, null);
    return new SendResult(view(companyId, id), props.getUrls().getMarketplace() + "/offers/" + token);
  }

  // ---------------- PDF ----------------
  private java.time.LocalDate issuedOn(QuotationView v) {
    Instant at = v.sentAt() != null ? v.sentAt() : v.createdAt();
    return at == null ? null : at.atZone(java.time.ZoneId.of("Asia/Baku")).toLocalDate();
  }

  @Transactional(readOnly = true)
  public QuotationPdfService.Pdf businessPdf(UUID companyId, UUID id) {
    QuotationView v = view(companyId, id);
    return pdf.render(v, issuedOn(v));
  }

  /** What the customer downloads from the offer page. Opening it counts as viewing, exactly like the page. */
  @Transactional
  public QuotationPdfService.Pdf publicPdf(String token) {
    publicView(token);
    Link l = byToken(token);
    QuotationView v = view(l.companyId(), l.id());
    return pdf.render(v, issuedOn(v));
  }

  private record Link(UUID id, UUID companyId, String status, LocalDate validUntil) {}

  private Link byToken(String token) {
    return jdbc.sql("SELECT id, company_id, status, valid_until FROM quotations WHERE token_hash = :h").param("h", Crypto.sha256(token))
        .query((rs, n) -> new Link(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getObject(4, LocalDate.class))).optional()
        .orElseThrow(() -> ApiException.notFound("OFFER_NOT_FOUND", "Təklif tapılmadı"));
  }

  @Transactional
  public PublicOffer publicView(String token) {
    Link l = byToken(token);
    String status = l.status();
    if (Set.of("SENT", "VIEWED").contains(status) && l.validUntil() != null && l.validUntil().isBefore(LocalDate.now())) {
      jdbc.sql("UPDATE quotations SET status = 'EXPIRED', updated_at = now() WHERE id = :i").param("i", l.id()).update();
      status = "EXPIRED";
    }
    if ("SENT".equals(status)) {
      jdbc.sql("UPDATE quotations SET status = 'VIEWED', viewed_at = now() WHERE id = :i").param("i", l.id()).update();
      status = "VIEWED";
      String title = jdbc.sql("SELECT code || ' — ' || title FROM quotations WHERE id = :i").param("i", l.id()).query(String.class).single();
      notifications.toCompany(l.companyId(), "quotations.view", "quotation.viewed", "Təklifə baxıldı", title, "/quotations/" + l.id());
    }
    QuotationView v = view(l.companyId(), l.id());
    boolean decided = Set.of("ACCEPTED", "REJECTED", "CONVERTED").contains(status);
    return new PublicOffer(v.code(), v.title(), status, v.currency(), v.notes(), v.terms(), v.validUntil(), "EXPIRED".equals(status), decided, v.selectedOptionId(), v.customerName(), v.options(), v.brand());
  }

  @Transactional
  public PublicOffer decide(String token, boolean accept, DecisionRequest r) {
    Link l = byToken(token);
    jdbc.sql("SELECT 1 FROM quotations WHERE id = :i FOR UPDATE").param("i", l.id()).query(Integer.class).single();
    String status = jdbc.sql("SELECT status FROM quotations WHERE id = :i").param("i", l.id()).query(String.class).single();
    if (!Set.of("SENT", "VIEWED").contains(status)) throw ApiException.conflict("OFFER_CLOSED", "Bu təklif artıq cavablandırılıb və ya müddəti bitib");
    if (l.validUntil() != null && l.validUntil().isBefore(LocalDate.now())) throw ApiException.conflict("OFFER_EXPIRED", "Təklifin müddəti bitib");
    if (accept) {
      if (r == null || r.optionId() == null) throw ApiException.invalid("optionId", "OPTION_REQUIRED", "Variant seçilməlidir");
      if (jdbc.sql("SELECT 1 FROM quotation_options WHERE id = :o AND quotation_id = :q").param("o", r.optionId()).param("q", l.id()).query(Integer.class).optional().isEmpty())
        throw ApiException.invalid("optionId", "OPTION_NOT_FOUND", "Variant tapılmadı");
    }
    jdbc.sql("UPDATE quotations SET status = :s, decided_at = now(), decision_note = :n, selected_option_id = :o, updated_at = now() WHERE id = :i")
        .param("s", accept ? "ACCEPTED" : "REJECTED").param("n", r == null ? null : Text.blankToNull(r.note())).param("o", accept ? r.optionId() : null).param("i", l.id()).update();
    var info = jdbc.sql("SELECT code || ' — ' || title, lead_id FROM quotations WHERE id = :i").param("i", l.id()).query((rs, n) -> new Object[] {rs.getString(1), rs.getObject(2, UUID.class)}).single();
    notifications.toCompanyWithEmail(l.companyId(), "quotations.view", accept ? "quotation.accepted" : "quotation.rejected", accept ? "Təklif qəbul edildi" : "Təklif rədd edildi",
        info[0] + (r != null && r.note() != null ? ": " + r.note() : ""), props.getUrls().getBusiness() + "/quotations/" + l.id());
    if (info[1] != null) {
      jdbc.sql("UPDATE leads SET status = CASE WHEN :a THEN 'NEGOTIATION' ELSE status END, updated_at = now() WHERE id = :l AND status IN ('OFFER_SENT','REQUIREMENTS_DEFINED','CONTACTED','NEW')").param("a", accept).param("l", info[1]).update();
      jdbc.sql("INSERT INTO lead_activities (id, lead_id, company_id, kind, body) VALUES (:id, :l, :c, 'QUOTATION', :b)").param("id", Ids.next()).param("l", info[1]).param("c", l.companyId()).param("b", accept ? "Müştəri təklifi qəbul etdi" : "Müştəri təklifi rədd etdi").update();
    }
    audit.log(accept ? "quotation.accepted" : "quotation.rejected", "QUOTATION", l.id(), l.companyId(), null);
    return publicView(token);
  }

  // ---------------- conversion ----------------
  @Transactional
  public UUID convert(UUID companyId, UUID id, ConvertRequest r) {
    var q = jdbc.sql("SELECT status, customer_id, currency, lead_id, selected_option_id FROM quotations WHERE id = :i AND company_id = :c FOR UPDATE").param("i", id).param("c", companyId)
        .query((rs, n) -> new Object[] {rs.getString(1), rs.getObject(2, UUID.class), rs.getString(3), rs.getObject(4, UUID.class), rs.getObject(5, UUID.class)}).optional()
        .orElseThrow(() -> ApiException.notFound("QUOTATION_NOT_FOUND", "Təklif tapılmadı"));
    if (!"ACCEPTED".equals(q[0])) throw ApiException.conflict("NOT_ACCEPTED", "Yalnız qəbul edilmiş təklif rezervasiyaya çevrilə bilər");
    UUID optionId = (UUID) q[4];
    var opt = jdbc.sql("SELECT title, start_date, end_date, travelers FROM quotation_options WHERE id = :o").param("o", optionId).query((rs, n) -> new Object[] {rs.getString(1), rs.getObject(2, LocalDate.class), rs.getObject(3, LocalDate.class), rs.getObject(4)}).single();
    List<ItemInput> items = jdbc.sql("SELECT description, quantity, unit_price FROM quotation_items WHERE option_id = :o ORDER BY position").param("o", optionId)
        .query((rs, n) -> new ItemInput(rs.getString(1), rs.getInt(2), rs.getBigDecimal(3))).list();
    int travelers = opt[3] == null ? 1 : (Integer) opt[3];
    UUID bookingId = bookings.createManual(companyId, new ManualBookingRequest("OFFICE", (UUID) q[1], null, null, null, null, travelers, 0, 0, null, (String) opt[0], (LocalDate) opt[1], (LocalDate) opt[2], (String) q[2], items, null,
        r == null ? null : r.initialStatus(), null, "Təklif " + id + " əsasında yaradıldı", r == null ? null : r.assignedMemberId(), (UUID) q[3], id, null), "QUOTATION");
    jdbc.sql("UPDATE quotations SET status = 'CONVERTED', booking_id = :b, updated_at = now() WHERE id = :i").param("b", bookingId).param("i", id).update();
    audit.log("quotation.converted", "QUOTATION", id, companyId, bookingId.toString());
    return bookingId;
  }

  // ---------------- reads ----------------
  @Transactional(readOnly = true)
  public QuotationView view(UUID companyId, UUID id) {
    var h = jdbc.sql(
            """
            SELECT q.*, cu.full_name AS cname, cu.phone AS cphone, cu.email AS cemail
            FROM quotations q JOIN customers cu ON cu.id = q.customer_id WHERE q.id = :i AND q.company_id = :c
            """)
        .param("i", id).param("c", companyId).query((rs, n) -> {
          Map<String, Object> m = new HashMap<>();
          for (String k : List.of("code", "title", "status", "currency", "notes", "terms", "decision_note", "cname", "cphone", "cemail")) m.put(k, rs.getString(k));
          for (String k : List.of("customer_id", "lead_id", "selected_option_id", "booking_id")) m.put(k, rs.getObject(k, UUID.class));
          m.put("valid_until", rs.getObject("valid_until", LocalDate.class));
          for (String k : List.of("sent_at", "viewed_at", "decided_at", "created_at")) m.put(k, rs.getTimestamp(k) == null ? null : rs.getTimestamp(k).toInstant());
          return m;
        }).optional().orElseThrow(() -> ApiException.notFound("QUOTATION_NOT_FOUND", "Təklif tapılmadı"));
    List<OptionView> options = new ArrayList<>();
    record Opt(UUID id, String title, String description, String duration, UUID tourId, LocalDate start, LocalDate end, Integer travelers, boolean rec, BigDecimal total, String inclusions) {}
    List<Opt> opts = jdbc.sql("SELECT id, title, description, duration, tour_id, start_date, end_date, travelers, recommended, total, inclusions FROM quotation_options WHERE quotation_id = :q ORDER BY position").param("q", id)
        .query((rs, n) -> new Opt(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4), rs.getObject(5, UUID.class), rs.getObject(6, LocalDate.class), rs.getObject(7, LocalDate.class), (Integer) rs.getObject(8), rs.getBoolean(9), rs.getBigDecimal(10), rs.getString(11))).list();
    for (Opt o : opts) {
      List<ItemView> items = jdbc.sql("SELECT description, quantity, unit_price, total FROM quotation_items WHERE option_id = :o ORDER BY position").param("o", o.id())
          .query((rs, n) -> new ItemView(rs.getString(1), rs.getInt(2), rs.getBigDecimal(3), rs.getBigDecimal(4))).list();
      options.add(new OptionView(o.id(), o.title(), o.description(), o.duration(), o.tourId(), o.start(), o.end(), o.travelers(), o.rec(), o.total(), splitInclusions(o.inclusions()), items));
    }
    Brand brand = jdbc.sql("SELECT brand_name, legal_name, voen, logo_file_id, phone, email, address, website FROM companies WHERE id = :c").param("c", companyId)
        .query((rs, n) -> new Brand(rs.getString(1), rs.getString(2), rs.getString(3), rs.getObject(4, UUID.class), rs.getString(5), rs.getString(6), rs.getString(7), rs.getString(8),
            jdbc.sql("SELECT bank_name, account_holder, iban, currency FROM company_bank_accounts WHERE company_id = :c ORDER BY is_primary DESC").param("c", companyId)
                .query((r2, i) -> new BankView(r2.getString(1), r2.getString(2), r2.getString(3), r2.getString(4))).list())).single();
    return new QuotationView(id, (String) h.get("code"), (String) h.get("title"), (String) h.get("status"), (UUID) h.get("customer_id"), (String) h.get("cname"), (String) h.get("cphone"), (String) h.get("cemail"),
        (UUID) h.get("lead_id"), (String) h.get("currency"), (String) h.get("notes"), (String) h.get("terms"), (LocalDate) h.get("valid_until"), (Instant) h.get("sent_at"), (Instant) h.get("viewed_at"), (Instant) h.get("decided_at"),
        (String) h.get("decision_note"), (UUID) h.get("selected_option_id"), (UUID) h.get("booking_id"), (Instant) h.get("created_at"), options, brand, null);
  }

  @Transactional(readOnly = true)
  public PageResponse<QuotationRow> list(UUID companyId, String status, String q, UUID customerId, Paging paging, String sort) {
    SqlQuery query = new SqlQuery(
        "q.id, q.code, q.title, q.status, q.customer_id, cu.full_name AS customer_name, q.currency, (SELECT min(total) FROM quotation_options o WHERE o.quotation_id = q.id) AS min_total, (SELECT max(total) FROM quotation_options o WHERE o.quotation_id = q.id) AS max_total, q.valid_until, q.created_at, q.sent_at",
        "quotations q JOIN customers cu ON cu.id = q.customer_id").where("q.company_id = :c", "c", companyId);
    query.whereIf(status, "q.status = :st", "st");
    query.whereIf(customerId, "q.customer_id = :cu", "cu");
    if (q != null && !q.isBlank()) query.where("(lower(q.title) LIKE :q OR lower(q.code) LIKE :q OR lower(cu.full_name) LIKE :q)", "q", "%" + q.trim().toLowerCase() + "%");
    String order = Sorts.order(sort, Map.of("createdAt", "q.created_at", "validUntil", "q.valid_until", "title", "q.title"), "q.created_at DESC", "q.id");
    return query.page(jdbc, paging, order, (rs, n) -> new QuotationRow(rs.getObject("id", UUID.class), rs.getString("code"), rs.getString("title"), rs.getString("status"), rs.getObject("customer_id", UUID.class), rs.getString("customer_name"),
        rs.getString("currency"), rs.getBigDecimal("min_total"), rs.getBigDecimal("max_total"), rs.getObject("valid_until", LocalDate.class), rs.getTimestamp("created_at").toInstant(), rs.getTimestamp("sent_at") == null ? null : rs.getTimestamp("sent_at").toInstant()));
  }
}
