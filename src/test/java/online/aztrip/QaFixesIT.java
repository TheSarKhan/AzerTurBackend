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
    var reg = post("/api/v1/auth/register", null, m("email", email, "password", "Secret123"));
    String token = reg.get("$.accessToken");
    var bad = put("/api/v1/auth/details", token, m("fullName", "1234 !!@@"));
    assertThat((String) bad.get("$.code")).as(bad.body()).isEqualTo("INVALID_NAME");
    assertThat(put("/api/v1/auth/details", token, m("fullName", "Əli Vəli-zadə")).status()).isEqualTo(200);

    for (int i = 0; i < 5; i++) post("/api/v1/auth/login", null, m("email", email, "password", "Wrong" + i + "pass"));
    assertThat((String) post("/api/v1/auth/login", null, m("email", email, "password", "Secret123")).get("$.code")).isEqualTo("ACCOUNT_LOCKED");
  }
}
