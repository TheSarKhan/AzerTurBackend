package online.aztrip.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.*;

/** Shared fixtures: an approved company with a published tour, created through the real approval flow. */
public abstract class MarketIT extends BaseIT {
  static final String IBAN = "AZ21NABZ00000000137010001944";

  public record Company(String token, String companyId, String email) {}

  /** A freshly registered marketplace customer: booking needs one. */
  protected String customerToken() {
    var reg = post("/api/v1/auth/register", null, m("email", "musteri" + SEQ.incrementAndGet() + "@example.com", "password", "Secret123", "fullName", "Sınaq Müştərisi"));
    assertThat(reg.status()).isEqualTo(201);
    return reg.get("$.accessToken");
  }

  protected String categoryId(String code) {
    return jdbc.sql("SELECT id::text FROM service_categories WHERE code = :c").param("c", code).query(String.class).single();
  }

  protected String cityId(String slug) {
    return jdbc.sql("SELECT id::text FROM cities WHERE slug = :s").param("s", slug).query(String.class).single();
  }

  protected String countryOfCity(String slug) {
    return jdbc.sql("SELECT country_id::text FROM cities WHERE slug = :s").param("s", slug).query(String.class).single();
  }

  /** Registers a company and takes it all the way to APPROVED through the real admin flow. */
  private static final java.util.concurrent.atomic.AtomicLong SEQ = new java.util.concurrent.atomic.AtomicLong(1_000_000_000L);

  protected Company approvedCompany(String brand, String ignoredVoen) {
    String voen = String.valueOf(SEQ.incrementAndGet());
    String email = "firma" + voen + "@example.com";
    var reg = post("/api/v1/public/partners/register", null, m("email", email, "password", "Secret123", "fullName", "Rəhbər " + brand, "phone", "0501234567", "legalName", brand + " MMC",
        "brandName", brand, "voen", voen, "activityType", "TOUR_OPERATOR", "categoryIds", List.of(categoryId("DOMESTIC_TOUR"), categoryId("INTERNATIONAL_TOUR"))));
    assertThat(reg.status()).isEqualTo(201);
    String token = reg.get("$.accessToken");
    String companyId = reg.get("$.me.company.id");
    jdbc.sql("UPDATE users SET email_verified_at = now() WHERE lower(email) = :e").param("e", email).update();

    // incomplete submission is refused with field level errors
    var early = post("/api/v1/business/company/submit", token, null);
    assertThat(early.status()).isEqualTo(422);
    assertThat((String) early.get("$.code")).isEqualTo("COMPANY_INCOMPLETE");

    var doc = upload(token, "DOCUMENT", PDF, "voen.pdf");
    assertThat(doc.status()).isEqualTo(201);
    assertThat(post("/api/v1/business/company/documents", token, m("kind", "VOEN_CERTIFICATE", "fileId", doc.get("$.id"))).status()).isEqualTo(201);
    assertThat(post("/api/v1/business/company/bank-accounts", token, m("bankName", "Kapital Bank", "accountHolder", brand + " MMC", "iban", IBAN, "currency", "AZN", "primary", true)).status()).isEqualTo(201);
    assertThat(post("/api/v1/business/company/bank-accounts", token, m("bankName", "X", "accountHolder", "Y", "iban", "AZ00INVALID", "currency", "AZN", "primary", false)).status()).isEqualTo(422);
    var upd = put("/api/v1/business/company", token, m("legalName", brand + " MMC", "brandName", brand, "voen", voen, "description", brand + " Azərbaycan və region üzrə turlar təşkil edən turizm şirkətidir.",
        "address", "Bakı, Nizami küç. 10", "email", email, "phone", "+994501234567", "representativeName", "Rəhbər " + brand, "representativePhone", "+994501234567"));
    assertThat(upd.status()).isEqualTo(200);
    var sub = post("/api/v1/business/company/submit", token, null);
    assertThat(sub.status()).isEqualTo(200);
    assertThat((String) sub.get("$.status")).isEqualTo("PENDING_REVIEW");

    // unapproved companies cannot publish
    assertThat(post("/api/v1/business/tours/" + UUID.randomUUID() + "/submit", token, null).status()).isEqualTo(403);

    String admin = adminToken();
    assertThat(post("/api/v1/admin/companies/" + companyId + "/review", admin, m("action", "REJECT")).status()).isEqualTo(422); // reason required
    var ok = post("/api/v1/admin/companies/" + companyId + "/review", admin, m("action", "APPROVE"));
    assertThat(ok.status()).isEqualTo(200);
    assertThat((String) ok.get("$.status")).isEqualTo("APPROVED");
    // log in again so the token carries the approved company state
    var login = post("/api/v1/business/auth/login", null, m("email", email, "password", "Secret123"));
    assertThat(login.status()).isEqualTo(200);
    return new Company(login.get("$.accessToken"), companyId, email);
  }

  protected String publishedTour(Company c, String title, int capacity, String citySlug) {
    var created = post("/api/v1/business/tours", c.token(), m("title", title, "categoryId", categoryId("DOMESTIC_TOUR"), "summary", "Qısa təsvir", "description",
        "Bu tur təbiət, dağ mənzərələri və yerli mətbəx ilə tanışlıq üçün hazırlanıb. Otel və nəqliyyat daxildir.", "countryId", countryOfCity(citySlug), "cityId", cityId(citySlug), "durationDays", 2, "durationNights", 1,
        "currency", "AZN", "priceMode", "PER_PERSON", "discountPercent", 10, "hotelName", "Qafqaz Resort", "hotelStars", 4, "mealPlan", "BB", "transferIncluded", true,
        "paymentTerms", "Ödəniş birbaşa şirkətə edilir", "cancellationTerms", "7 gün əvvəl ləğv pulsuzdur"));
    assertThat(created.status()).isEqualTo(201);
    String id = created.get("$.id");
    String base = "/api/v1/business/tours/" + id;
    var png = upload(c.token(), "TOUR_MEDIA", PNG, "cover.png");
    assertThat(png.status()).isEqualTo(201);
    assertThat(put(base + "/media", c.token(), List.of(m("fileId", png.get("$.id"), "alt", "Mənzərə"))).status()).isEqualTo(200);
    assertThat(put(base + "/itinerary", c.token(), List.of(m("dayNumber", 1, "title", "Gəliş", "description", "Yerləşmə"), m("dayNumber", 2, "title", "Qayıdış"))).status()).isEqualTo(200);
    assertThat(put(base + "/inclusions", c.token(), m("included", List.of("Otel", "Səhər yeməyi"), "excluded", List.of("Şəxsi xərclər"))).status()).isEqualTo(200);
    var rooms = put(base + "/rooms", c.token(), List.of(m("name", "Standart", "capacity", 2), m("name", "Lüks", "capacity", 2)));
    assertThat(rooms.status()).isEqualTo(200);
    String luxRoom = rooms.get("$.rooms[1].id");

    // not publishable without a departure
    var early = post(base + "/submit", c.token(), null);
    assertThat(early.status()).isEqualTo(422);

    String date = LocalDate.now().plusDays(30).toString();
    var dep = post(base + "/departures", c.token(), m("departureDate", date, "returnDate", LocalDate.now().plusDays(31).toString(), "capacity", capacity,
        "prices", List.of(m("passengerType", "ADULT", "amount", 200), m("passengerType", "CHILD", "amount", 120), m("passengerType", "INFANT", "amount", 0), m("roomOptionId", luxRoom, "passengerType", "ADULT", "amount", 260))));
    assertThat(dep.status()).isEqualTo(201);
    var submitted = post(base + "/submit", c.token(), null);
    assertThat(submitted.status()).isEqualTo(200);
    assertThat((String) submitted.get("$.status")).isEqualTo("PENDING_REVIEW");

    String admin = adminToken();
    var queue = get("/api/v1/admin/moderation?status=PENDING", admin);
    assertThat(queue.status()).isEqualTo(200);
    List<Map<String, Object>> items = queue.get("$.items");
    String reqId = (String) items.stream().filter(i -> id.equals(i.get("tourId"))).findFirst().orElseThrow().get("id");
    assertThat(post("/api/v1/admin/moderation/" + reqId + "/decision", admin, m("decision", "REJECT")).status()).isEqualTo(422);
    var decided = post("/api/v1/admin/moderation/" + reqId + "/decision", admin, m("decision", "APPROVE"));
    assertThat(decided.status()).isEqualTo(200);
    assertThat(get(base, c.token()).<String>get("$.status")).isEqualTo("PUBLISHED");
    return id;
  }

}
