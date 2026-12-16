package online.aztrip;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import online.aztrip.support.MarketIT;
import org.junit.jupiter.api.Test;

/** The rules behind the QA reports of December 2026. */
class QaFixesIT extends MarketIT {

  @Test
  void partyLimitsAreEnforcedByTheServer() {
    String customer = customerToken();
    for (var party : List.of(m("adults", 0), m("adults", 10), m("adults", 8, "children", 2), m("adults", 1, "infants", 2), m("adults", 1.5))) {
      var body = m("categoryId", get("/api/v1/public/reference/categories", null).<String>get("$[0].id"), "destinationText", "İstanbul", "contactName", "Test Müştəri",
          "contactPhone", "0501234567", "consentShare", true);
      body.putAll(party);
      var r = post("/api/v1/public/travel-requests", customer, body);
      assertThat(r.status()).as(party + " " + r.body()).isBetween(400, 422);
    }
  }

  @Test
  void theCustomerHearsAboutADecisionAndSeesWhy() {
    Company c = approvedCompany("Bildiriş Tur", "3333000011");
    String tourId = publishedTour(c, "Bildiriş üçün tur", 6, "quba");
    String slug = get("/api/v1/business/tours/" + tourId, c.token()).get("$.slug");
    String depId = get("/api/v1/public/tours/" + slug, null).get("$.departures[0].id");
    String customer = customerToken();
    var made = post("/api/v1/public/bookings", customer, m("tourId", tourId, "departureId", depId, "adults", 1, "acceptTerms", true, "contact", m("name", "Test Müştəri", "phone", "0501234568")));
    String bookingId = get("/api/v1/business/bookings?q=" + made.<String>get("$.code"), c.token()).get("$.items[0].id");

    post("/api/v1/business/bookings/" + bookingId + "/actions", c.token(), m("action", "REJECT", "reason", "Qrup dolub"));

    var inbox = get("/api/v1/me/notifications", customer);
    assertThat((String) inbox.get("$.items[0].link")).isEqualTo("/account/bookings/" + bookingId);
    assertThat((String) inbox.get("$.items[0].body")).contains("Qrup dolub");
    assertThat((String) get("/api/v1/me/bookings/" + bookingId, customer).get("$.reason")).isEqualTo("Qrup dolub");
  }

  @Test
  void fiveWrongPasswordsLockTheAccountAndNamesMustBeNames() {
    String email = "lock-" + System.nanoTime() + "@example.com";
    var reg = registerCustomer(email, "Secret123", "");
    String token = reg.get("$.accessToken");
    var bad = put("/api/v1/auth/details", token, m("fullName", "1234 !!@@"));
    assertThat((String) bad.get("$.code")).as(bad.body()).isEqualTo("INVALID_NAME");
    assertThat(put("/api/v1/auth/details", token, m("fullName", "Əli Vəli-zadə")).status()).isEqualTo(200);

    for (int i = 0; i < 5; i++) post("/api/v1/auth/login", null, m("email", email, "password", "Wrong" + i + "pass"));
    assertThat((String) post("/api/v1/auth/login", null, m("email", email, "password", "Secret123")).get("$.code")).isEqualTo("ACCOUNT_LOCKED");
  }

  @Test
  void anUnconfirmedRequestIsCancelledByTheCustomerAndAConfirmedOneOnlyAsked() {
    Company c = approvedCompany("Ləğv Tur", "3333000022");
    String tourId = publishedTour(c, "Ləğv üçün tur", 8, "quba");
    String slug = get("/api/v1/business/tours/" + tourId, c.token()).get("$.slug");
    String depId = get("/api/v1/public/tours/" + slug, null).get("$.departures[0].id");
    String customer = customerToken();

    String pending = book(c, tourId, depId, customer, "Birinci Ad", "0501230001");
    var cancelled = post("/api/v1/me/bookings/" + pending + "/cancel-request", customer, m("reason", "Planım dəyişdi"));
    assertThat((String) cancelled.get("$.status")).as(cancelled.body()).isEqualTo("cancelled");
    var mine = get("/api/v1/me/bookings/" + pending, customer);
    assertThat((String) mine.get("$.status")).isEqualTo("CANCELLED");
    assertThat(Double.parseDouble(mine.get("$.outstanding").toString())).isZero();
    var theirs = get("/api/v1/business/bookings/" + pending, c.token());
    assertThat((String) theirs.get("$.cancelReason")).contains("Planım dəyişdi");
    assertThat(Double.parseDouble(theirs.get("$.outstanding").toString())).isZero();

    String confirmed = book(c, tourId, depId, customer, "Birinci Ad", "0501230001");
    post("/api/v1/business/bookings/" + confirmed + "/actions", c.token(), m("action", "CONFIRM"));
    var asked = post("/api/v1/me/bookings/" + confirmed + "/cancel-request", customer, m("reason", "Gələ bilmirəm"));
    assertThat((String) asked.get("$.status")).as(asked.body()).isEqualTo("requested");
    var detail = get("/api/v1/business/bookings/" + confirmed, c.token());
    assertThat((String) detail.get("$.status")).isEqualTo("CONFIRMED");
    assertThat((Boolean) detail.get("$.cancellationRequested")).isTrue();
    assertThat((Boolean) get("/api/v1/business/bookings?status=CONFIRMED", c.token()).get("$.items[0].cancellationRequested")).isTrue();
  }

  @Test
  void theCustomersNewestNameReplacesTheOldOneButAStrangerCannotRenameThem() {
    Company c = approvedCompany("Ad Tur", "3333000033");
    String tourId = publishedTour(c, "Ad üçün tur", 8, "quba");
    String slug = get("/api/v1/business/tours/" + tourId, c.token()).get("$.slug");
    String depId = get("/api/v1/public/tours/" + slug, null).get("$.departures[0].id");
    String customer = customerToken();

    String first = book(c, tourId, depId, customer, "Köhnə Ad", "0501230002");
    book(c, tourId, depId, customer, "Yeni Ad", "0501230002");
    assertThat((String) get("/api/v1/business/customers?q=501230002", c.token()).get("$.items[0].fullName")).isEqualTo("Yeni Ad");
    assertThat((String) get("/api/v1/business/bookings/" + first, c.token()).get("$.contactName")).isEqualTo("Köhnə Ad");

    book(c, tourId, depId, customerToken(), "Yad Adam", "0501230002");
    assertThat((String) get("/api/v1/business/customers?q=501230002", c.token()).get("$.items[0].fullName")).isEqualTo("Yeni Ad");
  }

  private String book(Company c, String tourId, String depId, String customer, String name, String phone) {
    var made = post("/api/v1/public/bookings", customer, m("tourId", tourId, "departureId", depId, "adults", 1, "acceptTerms", true, "contact", m("name", name, "phone", phone)));
    assertThat(made.status()).as(made.body()).isEqualTo(201);
    return get("/api/v1/business/bookings?q=" + made.<String>get("$.code"), c.token()).get("$.items[0].id");
  }
}
