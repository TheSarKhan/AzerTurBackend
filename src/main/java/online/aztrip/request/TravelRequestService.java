package online.aztrip.request;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.*;
import lombok.RequiredArgsConstructor;
import online.aztrip.audit.AuditService;
import online.aztrip.booking.BookingDtos.ItemInput;
import online.aztrip.booking.BookingDtos.ManualBookingRequest;
import online.aztrip.booking.BookingService;
import online.aztrip.common.*;
import online.aztrip.crm.CustomerService;
import online.aztrip.crm.LeadService;
import online.aztrip.notification.EmailService;
import online.aztrip.notification.NotificationService;
import online.aztrip.request.RequestDtos.*;
import online.aztrip.security.CurrentUser;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Competitive travel requests: requester -> matching companies -> offers -> selection -> booking. */
@Service
@RequiredArgsConstructor
public class TravelRequestService {
  private final JdbcClient jdbc;
  private final AuditService audit;
  private final NotificationService notifications;
  private final EmailService email;
  private final BookingService bookings;
  private final CustomerService customers;
  private final AppProperties props;

  private static final Set<String> OPEN_STATUSES = Set.of("OPEN", "OFFERS_RECEIVED");

  private int config(String key, int def) {
    try {
      return Integer.parseInt(jdbc.sql("SELECT value FROM system_config WHERE key = :k").param("k", key).query(String.class).optional().orElse(String.valueOf(def)));
    } catch (NumberFormatException e) {
      return def;
    }
  }

  // ---------------- create and match ----------------
  @Transactional
  public Created create(CreateRequest r, UUID userId) {
    online.aztrip.common.Travelers.check(r.adults(), r.children(), r.infants());
    if (r.dateFrom() != null && r.dateFrom().isBefore(LocalDate.now())) throw ApiException.invalid("dateFrom", "PAST_DATE", "Keçmiş tarix seçilə bilməz");
    if (r.dateFrom() != null && r.dateTo() != null && r.dateTo().isBefore(r.dateFrom())) throw ApiException.invalid("dateTo", "INVALID_RANGE", "Bitmə tarixi başlanğıcdan əvvəl ola bilməz");
    if (r.budgetMin() != null && r.budgetMax() != null && r.budgetMin().compareTo(r.budgetMax()) > 0) throw ApiException.invalid("budgetMax", "INVALID_BUDGET", "Maksimum büdcə minimumdan az ola bilməz");
    if ((r.budgetMin() != null || r.budgetMax() != null) && r.currency() == null) throw ApiException.invalid("currency", "CURRENCY_REQUIRED", "Büdcə üçün valyuta seçin");
    if (r.destinationCountryId() == null && r.destinationCityId() == null && (r.destinationText() == null || r.destinationText().isBlank()))
      throw ApiException.invalid("destinationText", "DESTINATION_REQUIRED", "İstiqamət göstərilməlidir");
    boolean category = jdbc.sql("SELECT 1 FROM service_categories WHERE id = :c AND active").param("c", r.categoryId()).query(Integer.class).optional().isPresent();
    if (!category) throw ApiException.invalid("categoryId", "INVALID_CATEGORY", "Kateqoriya tapılmadı");

    UUID id = Ids.next();
    String code = jdbc.sql("SELECT 'TR-' || to_char(now(), 'YYYY') || '-' || nextval('request_code_seq')").query(String.class).single();
    String token = Crypto.randomToken(32);
    Instant expires = Instant.now().plus(config("travel_request.expiry_days", 14), ChronoUnit.DAYS);
    jdbc.sql(
            """
            INSERT INTO travel_requests (id, code, user_id, contact_name, contact_phone, contact_email, category_id, destination_country_id, destination_city_id, destination_text, origin_city_id, origin_text,
              date_from, date_to, flexible_days, adults, children, infants, budget_min, budget_max, currency, hotel_stars_min, meal_plan, extras, notes, consent_share, access_hash, expires_at)
            VALUES (:id, :code, :u, :cn, :cp, :ce, :cat, :dco, :dci, :dt, :oc, :ot, :df, :dto, :fl, :a, :ch, :inf, :bmin, :bmax, :cur, :hs, :mp, :ex, :no, true, :h, :exp)
            """)
        .param("id", id).param("code", code).param("u", userId).param("cn", r.contactName().trim()).param("cp", Text.phone(r.contactPhone())).param("ce", Text.email(Text.blankToNull(r.contactEmail())))
        .param("cat", r.categoryId()).param("dco", r.destinationCountryId()).param("dci", r.destinationCityId()).param("dt", Text.blankToNull(r.destinationText())).param("oc", r.originCityId())
        .param("ot", Text.blankToNull(r.originText())).param("df", r.dateFrom()).param("dto", r.dateTo()).param("fl", r.flexibleDays() == null ? 0 : r.flexibleDays()).param("a", r.adults()).param("ch", r.children())
        .param("inf", r.infants()).param("bmin", r.budgetMin()).param("bmax", r.budgetMax()).param("cur", r.currency()).param("hs", r.hotelStarsMin()).param("mp", Text.blankToNull(r.mealPlan()))
        .param("ex", Text.blankToNull(r.extras())).param("no", Text.blankToNull(r.notes())).param("h", Crypto.sha256(token)).param("exp", java.sql.Timestamp.from(expires)).update();

    int matched = match(id, r.categoryId(), r.destinationCountryId());
    String url = props.getUrls().getMarketplace() + "/travel-request/" + token;
    if (r.contactEmail() != null && !r.contactEmail().isBlank())
      email.queue(r.contactEmail(), "AzTrip: səyahət sorğunuz göndərildi (" + code + ")", "Salam " + r.contactName() + ",\n\nSorğunuz uyğun şirkətlərə göndərildi. Gələn təklifləri bu keçiddən izləyə bilərsiniz:\n" + url
          + "\n\nŞəxsi əlaqə məlumatlarınız yalnız təklifini seçdiyiniz şirkətlə paylaşılır.");
    audit.log("request.created", "TRAVEL_REQUEST", id, null, code);
    return new Created(code, "OPEN", token, url, matched);
  }

  /** Approved companies that sell the category, those with live tours to the destination country first. */
  private int match(UUID requestId, UUID categoryId, UUID countryId) {
    int max = config("travel_request.max_companies", 10);
    List<UUID> companies = jdbc.sql(
            """
            SELECT c.id FROM companies c JOIN company_service_categories x ON x.company_id = c.id AND x.category_id = :cat
            WHERE c.status = 'APPROVED'
            ORDER BY (CASE WHEN CAST(:country AS uuid) IS NOT NULL AND EXISTS (SELECT 1 FROM tours t WHERE t.company_id = c.id AND t.country_id = CAST(:country AS uuid) AND t.status = 'PUBLISHED') THEN 0 ELSE 1 END), random()
            LIMIT :n
            """)
        .param("cat", categoryId).param("country", countryId).param("n", max).query(UUID.class).list();
    String summary = jdbc.sql("SELECT sc.name_az || ' — ' || COALESCE(ci.name_az, co.name_az, tr.destination_text, '') FROM travel_requests tr JOIN service_categories sc ON sc.id = tr.category_id LEFT JOIN cities ci ON ci.id = tr.destination_city_id LEFT JOIN countries co ON co.id = tr.destination_country_id WHERE tr.id = :i")
        .param("i", requestId).query(String.class).single();
    for (UUID companyId : companies) {
      jdbc.sql("INSERT INTO request_assignments (id, request_id, company_id) VALUES (:id, :r, :c)").param("id", Ids.next()).param("r", requestId).param("c", companyId).update();
      notifications.toCompanyWithEmail(companyId, "requests.view", "request.new", "Yeni səyahət sorğusu", summary, props.getUrls().getBusiness() + "/requests/" + requestId);
    }
    return companies.size();
  }

  // ---------------- views ----------------
  private static final String SUMMARY_SELECT =
      """
      tr.id, tr.code, sc.name_az AS category, COALESCE(ci.name_az || ', ' || co.name_az, co.name_az, tr.destination_text) AS destination, COALESCE(oc.name_az, tr.origin_text) AS origin,
      tr.date_from, tr.date_to, tr.flexible_days, tr.adults, tr.children, tr.infants, tr.budget_min, tr.budget_max, tr.currency, tr.hotel_stars_min, tr.meal_plan, tr.extras, tr.notes, tr.status, tr.expires_at, tr.created_at
      """;
  private static final String SUMMARY_FROM =
      "travel_requests tr JOIN service_categories sc ON sc.id = tr.category_id LEFT JOIN cities ci ON ci.id = tr.destination_city_id LEFT JOIN countries co ON co.id = COALESCE(tr.destination_country_id, ci.country_id) LEFT JOIN cities oc ON oc.id = tr.origin_city_id";

  private static final RowMapper<RequestSummary> SUMMARY = (rs, n) -> new RequestSummary(rs.getObject("id", UUID.class), rs.getString("code"), rs.getString("category"), rs.getString("destination"), rs.getString("origin"),
      rs.getObject("date_from", LocalDate.class), rs.getObject("date_to", LocalDate.class), rs.getInt("flexible_days"), rs.getInt("adults"), rs.getInt("children"), rs.getInt("infants"), rs.getBigDecimal("budget_min"),
      rs.getBigDecimal("budget_max"), rs.getString("currency"), (Integer) rs.getObject("hotel_stars_min"), rs.getString("meal_plan"), rs.getString("extras"), rs.getString("notes"), rs.getString("status"),
      rs.getTimestamp("expires_at").toInstant(), rs.getTimestamp("created_at").toInstant());

  private RequestSummary summary(UUID id) {
    return jdbc.sql("SELECT " + SUMMARY_SELECT + " FROM " + SUMMARY_FROM + " WHERE tr.id = :i").param("i", id).query(SUMMARY).optional().orElseThrow(() -> ApiException.notFound("REQUEST_NOT_FOUND", "Sorğu tapılmadı"));
  }

  private List<OfferView> offers(UUID requestId, UUID onlyCompany) {
    return jdbc.sql(
            """
            SELECT o.id, o.company_id, c.brand_name, c.slug, c.logo_file_id, o.title, o.description, o.price, o.currency, o.hotel_name, o.nights, o.inclusions, o.valid_until, o.status, o.created_at
            FROM request_offers o JOIN companies c ON c.id = o.company_id
            WHERE o.request_id = :r AND o.status <> 'WITHDRAWN' AND (CAST(:co AS uuid) IS NULL OR o.company_id = CAST(:co AS uuid)) ORDER BY o.price, o.created_at
            """)
        .param("r", requestId).param("co", onlyCompany)
        .query((rs, n) -> new OfferView(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4), rs.getObject(5, UUID.class), rs.getString(6), rs.getString(7), rs.getBigDecimal(8),
            rs.getString(9), rs.getString(10), (Integer) rs.getObject(11), rs.getString(12), rs.getObject(13, LocalDate.class), rs.getString(14), rs.getTimestamp(15).toInstant())).list();
  }

  private UUID byToken(String token) {
    return jdbc.sql("SELECT id FROM travel_requests WHERE access_hash = :h").param("h", Crypto.sha256(token)).query(UUID.class).optional().orElseThrow(() -> ApiException.notFound("REQUEST_NOT_FOUND", "Sorğu tapılmadı"));
  }

  @Transactional(readOnly = true)
  public RequesterView viewByToken(String token) {
    return requesterView(byToken(token));
  }

  @Transactional(readOnly = true)
  public RequesterView viewForAccount(UUID userId, UUID id) {
    jdbc.sql("SELECT 1 FROM travel_requests WHERE id = :i AND user_id = :u").param("i", id).param("u", userId).query(Integer.class).optional().orElseThrow(() -> ApiException.notFound("REQUEST_NOT_FOUND", "Sorğu tapılmadı"));
    return requesterView(id);
  }

  private RequesterView requesterView(UUID id) {
    var c = jdbc.sql("SELECT contact_name, contact_phone, contact_email, selected_offer_id, booking_id FROM travel_requests WHERE id = :i").param("i", id)
        .query((rs, n) -> new Object[] {rs.getString(1), rs.getString(2), rs.getString(3), rs.getObject(4, UUID.class), rs.getObject(5, UUID.class)}).single();
    return new RequesterView(summary(id), (String) c[0], (String) c[1], (String) c[2], offers(id, null), (UUID) c[3], (UUID) c[4]);
  }

  @Transactional(readOnly = true)
  public PageResponse<MyRequestRow> forAccount(UUID userId, Paging paging) {
    SqlQuery q = new SqlQuery("tr.id, tr.code, sc.name_az AS category, COALESCE(ci.name_az, co.name_az, tr.destination_text) AS destination, tr.status, (SELECT count(*) FROM request_offers o WHERE o.request_id = tr.id AND o.status IN ('SUBMITTED','SELECTED')) AS offers, tr.created_at",
        "travel_requests tr JOIN service_categories sc ON sc.id = tr.category_id LEFT JOIN cities ci ON ci.id = tr.destination_city_id LEFT JOIN countries co ON co.id = tr.destination_country_id").where("tr.user_id = :u", "u", userId);
    return q.page(jdbc, paging, "tr.created_at DESC, tr.id", (rs, n) -> new MyRequestRow(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getLong(6), rs.getTimestamp(7).toInstant()));
  }

  // ---------------- requester actions ----------------
  @Transactional
  public SelectResult select(UUID requestId, UUID offerId) {
    var req = jdbc.sql("SELECT status, contact_name, contact_phone, contact_email, user_id, adults, children, infants, date_from, date_to, code FROM travel_requests WHERE id = :i FOR UPDATE").param("i", requestId)
        .query((rs, n) -> new Object[] {rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getObject(5, UUID.class), rs.getInt(6), rs.getInt(7), rs.getInt(8), rs.getObject(9, LocalDate.class),
            rs.getObject(10, LocalDate.class), rs.getString(11)}).optional().orElseThrow(() -> ApiException.notFound("REQUEST_NOT_FOUND", "Sorğu tapılmadı"));
    if (!OPEN_STATUSES.contains((String) req[0])) throw ApiException.conflict("REQUEST_CLOSED", "Bu sorğu üzrə təklif seçmək mümkün deyil");
    var offer = jdbc.sql("SELECT company_id, title, price, currency, valid_until, status FROM request_offers WHERE id = :o AND request_id = :r FOR UPDATE").param("o", offerId).param("r", requestId)
        .query((rs, n) -> new Object[] {rs.getObject(1, UUID.class), rs.getString(2), rs.getBigDecimal(3), rs.getString(4), rs.getObject(5, LocalDate.class), rs.getString(6)}).optional().orElseThrow(() -> ApiException.notFound("OFFER_NOT_FOUND", "Təklif tapılmadı"));
    if (!"SUBMITTED".equals(offer[5])) throw ApiException.conflict("OFFER_UNAVAILABLE", "Bu təklif artıq mövcud deyil");
    if (offer[4] != null && ((LocalDate) offer[4]).isBefore(LocalDate.now())) throw ApiException.conflict("OFFER_EXPIRED", "Təklifin müddəti bitib");
    UUID companyId = (UUID) offer[0];

    // Contact data is shared only now, and only with the chosen company.
    UUID customerId = customers.findOrCreate(companyId, (String) req[1], (String) req[2], (String) req[3], "TRAVEL_REQUEST", (UUID) req[4]);
    int travelers = Math.max(1, (int) req[5] + (int) req[6]);
    var items = List.of(new ItemInput(((String) offer[1]).length() > 240 ? ((String) offer[1]).substring(0, 240) : (String) offer[1], 1, (BigDecimal) offer[2]));
    UUID bookingId = bookings.createManual(companyId, new ManualBookingRequest("OTHER", customerId, null, null, null, null, (int) req[5], (int) req[6], (int) req[7], null, (String) offer[1], (LocalDate) req[8], (LocalDate) req[9],
        (String) offer[3], items, null, "NEW", "Səyahət sorğusu " + req[10] + " üzrə seçilmiş təklif", null, null, null, null, null), "TRAVEL_REQUEST");
    jdbc.sql("UPDATE bookings SET travel_request_id = :r, account_user_id = :u WHERE id = :b").param("r", requestId).param("u", req[4]).param("b", bookingId).update();
    jdbc.sql("UPDATE request_offers SET status = CASE WHEN id = :o THEN 'SELECTED' ELSE 'REJECTED' END, updated_at = now() WHERE request_id = :r AND status = 'SUBMITTED'").param("o", offerId).param("r", requestId).update();
    jdbc.sql("UPDATE request_assignments SET status = 'CLOSED' WHERE request_id = :r AND company_id <> :c").param("r", requestId).param("c", companyId).update();
    jdbc.sql("UPDATE travel_requests SET status = 'CONVERTED', selected_offer_id = :o, booking_id = :b, updated_at = now(), version = version + 1 WHERE id = :r").param("o", offerId).param("b", bookingId).param("r", requestId).update();

    // lead for the chosen company so it appears in their pipeline
    UUID leadId = Ids.next();
    jdbc.sql("INSERT INTO leads (id, company_id, customer_id, title, contact_name, contact_phone, contact_email, source, status, travel_request_id, booking_id, amount, currency, position, closed_at) "
            + "VALUES (:id, :c, :cu, :t, :n, :p, :e, 'TRAVEL_REQUEST', 'WON', :tr, :b, :am, :cur, 1024, now())")
        .param("id", leadId).param("c", companyId).param("cu", customerId).param("t", "Sorğu " + req[10]).param("n", req[1]).param("p", req[2]).param("e", req[3]).param("tr", requestId).param("b", bookingId)
        .param("am", offer[2]).param("cur", offer[3]).update();
    jdbc.sql("UPDATE bookings SET lead_id = :l WHERE id = :b").param("l", leadId).param("b", bookingId).update();
    String bookingCode = jdbc.sql("SELECT code FROM bookings WHERE id = :b").param("b", bookingId).query(String.class).single();
    notifications.toCompanyWithEmail(companyId, "bookings.view", "request.selected", "Təklifiniz seçildi", req[10] + " — " + req[1] + " (" + bookingCode + ")", props.getUrls().getBusiness() + "/bookings/" + bookingId);
    List<UUID> others = jdbc.sql("SELECT company_id FROM request_offers WHERE request_id = :r AND status = 'REJECTED'").param("r", requestId).query(UUID.class).list();
    for (UUID o : others) notifications.toCompany(o, "requests.view", "request.not_selected", "Başqa təklif seçildi", String.valueOf(req[10]), props.getUrls().getBusiness() + "/requests/" + requestId);
    audit.log("request.offer_selected", "TRAVEL_REQUEST", requestId, companyId, offerId.toString());
    return new SelectResult(bookingCode, "NEW");
  }

  @Transactional
  public SelectResult selectByToken(String token, UUID offerId) {
    return select(byToken(token), offerId);
  }

  @Transactional
  public SelectResult selectForAccount(UUID userId, UUID requestId, UUID offerId) {
    jdbc.sql("SELECT 1 FROM travel_requests WHERE id = :i AND user_id = :u").param("i", requestId).param("u", userId).query(Integer.class).optional().orElseThrow(() -> ApiException.notFound("REQUEST_NOT_FOUND", "Sorğu tapılmadı"));
    return select(requestId, offerId);
  }

  @Transactional
  public void close(UUID requestId) {
    int n = jdbc.sql("UPDATE travel_requests SET status = 'CLOSED', updated_at = now() WHERE id = :i AND status IN ('OPEN','OFFERS_RECEIVED')").param("i", requestId).update();
    if (n == 0) throw ApiException.conflict("REQUEST_CLOSED", "Sorğu artıq bağlanıb");
    jdbc.sql("UPDATE request_assignments SET status = 'CLOSED' WHERE request_id = :r").param("r", requestId).update();
    jdbc.sql("UPDATE request_offers SET status = 'EXPIRED' WHERE request_id = :r AND status = 'SUBMITTED'").param("r", requestId).update();
    audit.log("request.closed", "TRAVEL_REQUEST", requestId, null, null);
  }

  @Transactional
  public void closeByToken(String token) {
    close(byToken(token));
  }

  @Transactional
  public void closeForAccount(UUID userId, UUID id) {
    jdbc.sql("SELECT 1 FROM travel_requests WHERE id = :i AND user_id = :u").param("i", id).param("u", userId).query(Integer.class).optional().orElseThrow(() -> ApiException.notFound("REQUEST_NOT_FOUND", "Sorğu tapılmadı"));
    close(id);
  }

  // ---------------- company side ----------------
  @Transactional(readOnly = true)
  public PageResponse<CompanyRequestRow> companyList(UUID companyId, String state, Paging paging) {
    SqlQuery q = new SqlQuery(
        "tr.id, tr.code, sc.name_az AS category, COALESCE(ci.name_az, co.name_az, tr.destination_text) AS destination, tr.date_from, tr.adults + tr.children AS travelers, tr.budget_max, tr.currency, tr.status AS request_status, a.status AS assignment_status, o.status AS offer_status, tr.created_at, tr.expires_at",
        "request_assignments a JOIN travel_requests tr ON tr.id = a.request_id JOIN service_categories sc ON sc.id = tr.category_id LEFT JOIN cities ci ON ci.id = tr.destination_city_id LEFT JOIN countries co ON co.id = tr.destination_country_id LEFT JOIN request_offers o ON o.request_id = tr.id AND o.company_id = a.company_id")
        .where("a.company_id = :c", "c", companyId);
    if ("open".equals(state)) q.where("tr.status IN ('OPEN','OFFERS_RECEIVED') AND a.status IN ('ASSIGNED','VIEWED','OFFERED') AND tr.expires_at > now()");
    else if ("offered".equals(state)) q.where("o.id IS NOT NULL");
    else if ("closed".equals(state)) q.where("(tr.status NOT IN ('OPEN','OFFERS_RECEIVED') OR a.status IN ('DECLINED','CLOSED'))");
    return q.page(jdbc, paging, "tr.created_at DESC, tr.id", (rs, n) -> new CompanyRequestRow(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4), rs.getObject(5, LocalDate.class), rs.getInt(6), rs.getBigDecimal(7), rs.getString(8),
        rs.getString(9), rs.getString(10), rs.getString(11), rs.getTimestamp(12).toInstant(), rs.getTimestamp(13).toInstant()));
  }

  private String assignmentStatus(UUID companyId, UUID requestId) {
    return jdbc.sql("SELECT status FROM request_assignments WHERE request_id = :r AND company_id = :c").param("r", requestId).param("c", companyId).query(String.class).optional()
        .orElseThrow(() -> ApiException.notFound("REQUEST_NOT_FOUND", "Sorğu tapılmadı"));
  }

  @Transactional
  public CompanyRequestView companyView(UUID companyId, UUID requestId) {
    String status = assignmentStatus(companyId, requestId);
    if ("ASSIGNED".equals(status)) jdbc.sql("UPDATE request_assignments SET status = 'VIEWED', viewed_at = now() WHERE request_id = :r AND company_id = :c").param("r", requestId).param("c", companyId).update();
    var r = jdbc.sql("SELECT selected_offer_id, contact_name, contact_phone, contact_email, consent_share FROM travel_requests WHERE id = :i").param("i", requestId)
        .query((rs, n) -> new Object[] {rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4), rs.getBoolean(5)}).single();
    List<OfferView> mine = offers(requestId, companyId);
    OfferView my = mine.isEmpty() ? null : mine.get(0);
    boolean shared = my != null && "SELECTED".equals(my.status()) && (boolean) r[4];
    return new CompanyRequestView(summary(requestId), "ASSIGNED".equals(status) ? "VIEWED" : status, my, shared ? (String) r[1] : null, shared ? (String) r[2] : null, shared ? (String) r[3] : null, shared);
  }

  @Transactional
  public void decline(UUID companyId, UUID requestId) {
    String status = assignmentStatus(companyId, requestId);
    if ("OFFERED".equals(status)) throw ApiException.conflict("ALREADY_OFFERED", "Təklif verilib, əvvəlcə geri çəkin");
    jdbc.sql("UPDATE request_assignments SET status = 'DECLINED' WHERE request_id = :r AND company_id = :c").param("r", requestId).param("c", companyId).update();
    audit.log("request.declined", "TRAVEL_REQUEST", requestId, companyId, null);
  }

  @Transactional
  public OfferView submitOffer(UUID companyId, UUID requestId, OfferRequest o) {
    String assignment = assignmentStatus(companyId, requestId);
    if (Set.of("DECLINED", "CLOSED").contains(assignment)) throw ApiException.conflict("ASSIGNMENT_CLOSED", "Bu sorğu üzrə təklif vermək mümkün deyil");
    var req = jdbc.sql("SELECT status, expires_at, contact_email, contact_name, code FROM travel_requests WHERE id = :i FOR UPDATE").param("i", requestId)
        .query((rs, n) -> new Object[] {rs.getString(1), rs.getTimestamp(2).toInstant(), rs.getString(3), rs.getString(4), rs.getString(5)}).single();
    if (!OPEN_STATUSES.contains((String) req[0]) || ((Instant) req[1]).isBefore(Instant.now())) throw ApiException.conflict("REQUEST_CLOSED", "Bu sorğu artıq bağlanıb");
    if (jdbc.sql("SELECT 1 FROM currencies WHERE code = :c AND active").param("c", o.currency()).query(Integer.class).optional().isEmpty()) throw ApiException.invalid("currency", "INVALID_CURRENCY", "Valyuta yanlışdır");
    if (o.validUntil() != null && o.validUntil().isBefore(LocalDate.now())) throw ApiException.invalid("validUntil", "PAST_DATE", "Etibarlılıq tarixi keçmişdə ola bilməz");
    if (o.tourId() != null && jdbc.sql("SELECT 1 FROM tours WHERE id = :t AND company_id = :c").param("t", o.tourId()).param("c", companyId).query(Integer.class).optional().isEmpty()) throw ApiException.invalid("tourId", "TOUR_NOT_FOUND", "Tur tapılmadı");
    boolean update = jdbc.sql("SELECT status FROM request_offers WHERE request_id = :r AND company_id = :c").param("r", requestId).param("c", companyId).query(String.class).optional().map(s -> {
      if (!Set.of("SUBMITTED", "WITHDRAWN").contains(s)) throw ApiException.conflict("OFFER_LOCKED", "Təklif artıq qərara bağlanıb");
      return true;
    }).orElse(false);
    UUID id;
    if (update) {
      id = jdbc.sql("SELECT id FROM request_offers WHERE request_id = :r AND company_id = :c").param("r", requestId).param("c", companyId).query(UUID.class).single();
      jdbc.sql("UPDATE request_offers SET title = :t, description = :d, price = :p, currency = :cur, hotel_name = :h, nights = :n, inclusions = :i, valid_until = :v, tour_id = :tour, status = 'SUBMITTED', updated_at = now() WHERE id = :id")
          .param("t", o.title().trim()).param("d", Text.blankToNull(o.description())).param("p", o.price()).param("cur", o.currency()).param("h", Text.blankToNull(o.hotelName())).param("n", o.nights()).param("i", Text.blankToNull(o.inclusions()))
          .param("v", o.validUntil()).param("tour", o.tourId()).param("id", id).update();
    } else {
      id = Ids.next();
      jdbc.sql("INSERT INTO request_offers (id, request_id, company_id, title, description, price, currency, hotel_name, nights, inclusions, valid_until, tour_id, created_by) VALUES (:id, :r, :c, :t, :d, :p, :cur, :h, :n, :i, :v, :tour, :by)")
          .param("id", id).param("r", requestId).param("c", companyId).param("t", o.title().trim()).param("d", Text.blankToNull(o.description())).param("p", o.price()).param("cur", o.currency()).param("h", Text.blankToNull(o.hotelName()))
          .param("n", o.nights()).param("i", Text.blankToNull(o.inclusions())).param("v", o.validUntil()).param("tour", o.tourId()).param("by", CurrentUser.userId()).update();
    }
    jdbc.sql("UPDATE request_assignments SET status = 'OFFERED' WHERE request_id = :r AND company_id = :c").param("r", requestId).param("c", companyId).update();
    jdbc.sql("UPDATE travel_requests SET status = 'OFFERS_RECEIVED', updated_at = now() WHERE id = :r AND status = 'OPEN'").param("r", requestId).update();
    if (!update && req[2] != null) email.queue((String) req[2], "AzTrip: sorğunuza yeni təklif gəldi (" + req[4] + ")", "Salam " + req[3] + ",\n\nSorğunuza yeni təklif daxil oldu. Təklifləri müqayisə etmək üçün sorğu səhifənizə baxın: " + props.getUrls().getMarketplace() + "/travel-request");
    UUID owner = jdbc.sql("SELECT user_id FROM travel_requests WHERE id = :r").param("r", requestId).query(UUID.class).optional().orElse(null);
    if (owner != null && !update) notifications.toUser(owner, null, "request.offer", "Sorğunuza yeni təklif gəldi", String.valueOf(req[4]), "/account/requests/" + requestId);
    audit.log("request.offer_submitted", "TRAVEL_REQUEST", requestId, companyId, o.price() + " " + o.currency());
    return offers(requestId, companyId).get(0);
  }

  @Transactional
  public void withdrawOffer(UUID companyId, UUID requestId) {
    int n = jdbc.sql("UPDATE request_offers SET status = 'WITHDRAWN', updated_at = now() WHERE request_id = :r AND company_id = :c AND status = 'SUBMITTED'").param("r", requestId).param("c", companyId).update();
    if (n == 0) throw ApiException.notFound("OFFER_NOT_FOUND", "Təklif tapılmadı və ya artıq qərara bağlanıb");
    jdbc.sql("UPDATE request_assignments SET status = 'VIEWED' WHERE request_id = :r AND company_id = :c").param("r", requestId).param("c", companyId).update();
    jdbc.sql("UPDATE travel_requests SET status = 'OPEN' WHERE id = :r AND status = 'OFFERS_RECEIVED' AND NOT EXISTS (SELECT 1 FROM request_offers WHERE request_id = :r AND status = 'SUBMITTED')").param("r", requestId).update();
    audit.log("request.offer_withdrawn", "TRAVEL_REQUEST", requestId, companyId, null);
  }

  // ---------------- admin ----------------
  @Transactional(readOnly = true)
  public PageResponse<AdminRequestRow> adminList(String status, String q, Paging paging) {
    SqlQuery query = new SqlQuery(
        "tr.id, tr.code, sc.name_az AS category, COALESCE(ci.name_az, co.name_az, tr.destination_text) AS destination, tr.contact_name, tr.status, (SELECT count(*) FROM request_offers o WHERE o.request_id = tr.id AND o.status <> 'WITHDRAWN') AS offers, (SELECT count(*) FROM request_assignments a WHERE a.request_id = tr.id) AS companies, tr.created_at",
        "travel_requests tr JOIN service_categories sc ON sc.id = tr.category_id LEFT JOIN cities ci ON ci.id = tr.destination_city_id LEFT JOIN countries co ON co.id = tr.destination_country_id");
    query.whereIf(status, "tr.status = :s", "s");
    if (q != null && !q.isBlank()) query.where("(lower(tr.code) LIKE :q OR lower(tr.contact_name) LIKE :q OR tr.contact_phone LIKE :q)", "q", "%" + q.trim().toLowerCase() + "%");
    return query.page(jdbc, paging, "tr.created_at DESC, tr.id", (rs, n) -> new AdminRequestRow(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6), rs.getLong(7), rs.getLong(8), rs.getTimestamp(9).toInstant()));
  }

  @Transactional(readOnly = true)
  public RequesterView adminView(UUID id) {
    return requesterView(id);
  }
}
