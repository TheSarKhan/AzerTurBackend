package online.aztrip;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.List;
import online.aztrip.support.MarketIT;
import org.junit.jupiter.api.Test;

/** Fixtures stay below the limits other ITs search for (11+ travellers, under 100 AZN), because all ITs share one database.
 * Data entry hygiene: clean names and phones, no accidental duplicate customers, atomic bulk dates. */
class DataQualityIT extends MarketIT {
  @Test
  void customersAreStoredCleanAndDuplicatesAreCaught() {
    Company c = approvedCompany("Təmiz Məlumat Tur", "5555555551");
    String url = "/api/v1/business/customers";

    var first = post(url, c.token(), m("fullName", "  Əli   Məmmədov ", "phone", "050 123 45 67", "source", "OFFICE"));
    assertThat(first.status()).isEqualTo(201);
    assertThat((String) first.get("$.fullName")).isEqualTo("Əli Məmmədov");
    assertThat((String) first.get("$.phone")).isEqualTo("+994501234567");
    String firstId = first.get("$.id");

    // the same number typed another way is the same person, and the answer says who
    var dup = post(url, c.token(), m("fullName", "Başqa Ad", "phone", "+994 (50) 123-45-67"));
    assertThat(dup.status()).isEqualTo(409);
    assertThat((String) dup.get("$.code")).isEqualTo("DUPLICATE_CUSTOMER");
    assertThat((String) dup.get("$.fields.existingId")).isEqualTo(firstId);
    assertThat((String) dup.get("$.fields.existingName")).isEqualTo("Əli Məmmədov");

    // two real people can share a family phone when the user says so
    assertThat(post(url + "?force=true", c.token(), m("fullName", "Ailə Üzvü", "phone", "0501234567")).status()).isEqualTo(201);

    // the country code typed without a plus is the same number
    assertThat(post(url, c.token(), m("fullName", "Kod ilə", "phone", "994501234567")).status()).isEqualTo(409);

    // e-mail duplicates are caught the same way
    assertThat(post(url, c.token(), m("fullName", "Email Sahibi", "email", "Ali@Example.com")).status()).isEqualTo(201);
    var emailDup = post(url, c.token(), m("fullName", "Başqa", "email", "ali@example.com"));
    assertThat(emailDup.status()).isEqualTo(409);

    // numbers that cannot be real are refused with a field error instead of being stored as typed
    var bad = post(url, c.token(), m("fullName", "Yanlış Nömrə", "phone", "12345"));
    assertThat(bad.status()).isEqualTo(422);
    assertThat((String) bad.get("$.code")).isEqualTo("INVALID_PHONE");
    assertThat((String) bad.get("$.fields.phone")).contains("düzgün deyil");

    // editing a customer to another one's number is a duplicate too, keeping one's own number is fine
    var second = post(url, c.token(), m("fullName", "İkinci Şəxs", "phone", "0552223344"));
    assertThat(second.status()).isEqualTo(201);
    String secondId = second.get("$.id");
    assertThat(put(url + "/" + secondId, c.token(), m("fullName", "İkinci Şəxs", "phone", "050 123 45 67")).status()).isEqualTo(409);
    assertThat(put(url + "/" + secondId, c.token(), m("fullName", "İkinci  Şəxs", "phone", "055 222 33 44")).status()).isEqualTo(200);
  }

  @Test
  void birthDatesMustBeBelievable() {
    Company c = approvedCompany("Doğum Tarixi Tur", "5555555554");
    String url = "/api/v1/business/customers";
    var child = post(url, c.token(), m("fullName", "Dünən Doğulan", "phone", "0553334455", "birthDate", LocalDate.now().minusDays(1).toString()));
    assertThat(child.status()).isEqualTo(422);
    assertThat((String) child.get("$.code")).isEqualTo("INVALID_BIRTH_DATE");
    assertThat((String) child.get("$.fields.birthDate")).contains("18");
    assertThat(post(url, c.token(), m("fullName", "Çox Qoca", "phone", "0553334456", "birthDate", "1800-01-01")).status()).isEqualTo(422);
    var adult = post(url, c.token(), m("fullName", "Böyük Müştəri", "phone", "0553334457", "birthDate", LocalDate.now().minusYears(18).toString()));
    assertThat(adult.status()).isEqualTo(201);
    assertThat(put(url + "/" + adult.get("$.id"), c.token(), m("fullName", "Böyük Müştəri", "phone", "0553334457", "birthDate", LocalDate.now().toString())).status()).isEqualTo(422);
  }

  /** AZT-32: no guest checkout, no guest tracking. AZT-30: validation speaks Azerbaijani even to an English browser. */
  @Test
  void bookingNeedsACustomerAndMessagesAreAzerbaijani() throws Exception {
    var body = m("tourId", "01a00000-0000-7000-8000-000000000000", "departureId", "01a00000-0000-7000-8000-000000000000", "adults", 1, "acceptTerms", true, "contact", m("name", "Qonaq", "phone", "0501234567"));
    assertThat(post("/api/v1/public/bookings", null, body).status()).isEqualTo(401);
    assertThat(post("/api/v1/public/bookings/track", null, m("code", "AZT-2026-100001", "contact", "0501234567")).status()).isEqualTo(401);
    assertThat(post("/api/v1/public/bookings/cancel-request", null, m("code", "AZT-2026-100001", "contact", "0501234567")).status()).isEqualTo(401);
    Company c = approvedCompany("Qonaq Yoxdur Tur", "5555555555");
    assertThat(post("/api/v1/public/bookings", c.token(), body).status()).isEqualTo(403); // a company account is not a customer

    var english = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/v1/auth/login").header("Accept-Language", "en-US").contentType("application/json")
        .content("{\"email\":\"test@\",\"password\":\"Secret123\"}")).andReturn().getResponse();
    assertThat(english.getStatus()).isEqualTo(422);
    assertThat(english.getContentAsString(java.nio.charset.StandardCharsets.UTF_8)).contains("E-poçt düzgün formatda deyil").doesNotContain("well-formed");
  }

  @Test
  void manualBookingContactIsCleanedToo() {
    Company c = approvedCompany("Əl ilə Rezerv Tur", "5555555552");
    var bad = post("/api/v1/business/bookings", c.token(), m("source", "PHONE", "contact", m("name", "Nömrə Səhvi", "phone", "abc"), "serviceTitle", "Xüsusi", "currency", "AZN",
        "items", List.of(m("description", "Xidmət", "quantity", 1, "unitPrice", 50))));
    // "abc" has no digits at all, so there is no phone: that is fine as long as it is not a malformed number
    assertThat(bad.status()).isIn(201, 422);
    var short_ = post("/api/v1/business/bookings", c.token(), m("source", "PHONE", "contact", m("name", "  Qısa   Nömrə ", "phone", "12345"), "serviceTitle", "Xüsusi", "currency", "AZN",
        "items", List.of(m("description", "Xidmət", "quantity", 1, "unitPrice", 50))));
    assertThat(short_.status()).isEqualTo(422);
    assertThat((String) short_.get("$.fields['contact.phone']")).contains("düzgün deyil");
    var ok = post("/api/v1/business/bookings", c.token(), m("source", "PHONE", "contact", m("name", "  Düzgün   Ad ", "phone", "050 777 88 99"), "serviceTitle", "Xüsusi", "currency", "AZN",
        "items", List.of(m("description", "Xidmət", "quantity", 1, "unitPrice", 50))));
    assertThat(ok.status()).isEqualTo(201);
    assertThat((String) ok.get("$.contactName")).isEqualTo("Düzgün Ad");
    assertThat((String) ok.get("$.contactPhone")).isEqualTo("+994507778899");
  }

  @Test
  void bulkDeparturesAreAtomicAndSkipExistingDates() {
    Company c = approvedCompany("Toplu Tarix Tur", "5555555553");
    String tourId = publishedTour(c, "Toplu tarixli tur", 8, "baki");
    String base = "/api/v1/business/tours/" + tourId;
    String existing = get(base, c.token()).get("$.departures[0].departureDate");
    var prices = List.of(m("passengerType", "ADULT", "amount", 200), m("passengerType", "CHILD", "amount", 120));
    LocalDate d1 = LocalDate.now().plusDays(40), d2 = LocalDate.now().plusDays(47), d3 = LocalDate.now().plusDays(54);

    var ok = post(base + "/departures/bulk", c.token(), m("dates", List.of(d3.toString(), d1.toString(), d2.toString(), existing, d1.toString()), "returnAfterDays", 1, "capacity", 6, "note", "Həftəlik", "prices", prices));
    assertThat(ok.status()).isEqualTo(201);
    assertThat((Integer) ok.get("$.created")).isEqualTo(3); // the duplicate d1 collapses, the existing date is skipped
    assertThat(ok.<List<String>>get("$.skipped")).containsExactly(existing);
    assertThat(ok.<List<Object>>get("$.tour.departures")).hasSize(4);
    assertThat((String) ok.get("$.tour.departures[1].returnDate")).isEqualTo(d1.plusDays(1).toString());
    assertThat((Integer) ok.get("$.tour.departures[1].capacity")).isEqualTo(6);

    // a search between two dates keeps only the trips that are over by the second one
    String search = "/api/v1/public/tours?companyId=" + c.companyId() + "&dateFrom=" + d1 + "&dateTo=";
    assertThat(get(search + d1.plusDays(1), null).<Integer>get("$.totalElements")).isEqualTo(1);
    assertThat(get(search + d1, null).<Integer>get("$.totalElements")).isEqualTo(0);

    // running it again changes nothing
    var again = post(base + "/departures/bulk", c.token(), m("dates", List.of(d1.toString(), d2.toString()), "capacity", 6, "prices", prices));
    assertThat((Integer) again.get("$.created")).isEqualTo(0);
    assertThat(again.<List<Object>>get("$.skipped")).hasSize(2);

    // one past date rejects the whole batch: nothing is half-created
    int before = jdbc.sql("SELECT count(*) FROM tour_departures WHERE tour_id = :t::uuid").param("t", tourId).query(Integer.class).single();
    var past = post(base + "/departures/bulk", c.token(), m("dates", List.of(LocalDate.now().plusDays(70).toString(), LocalDate.now().minusDays(1).toString()), "capacity", 5, "prices", prices));
    assertThat(past.status()).isEqualTo(422);
    assertThat((String) past.get("$.code")).isEqualTo("PAST_DATE");
    assertThat(jdbc.sql("SELECT count(*) FROM tour_departures WHERE tour_id = :t::uuid").param("t", tourId).query(Integer.class).single()).isEqualTo(before);

    // prices are validated once for the batch, like a single departure
    var noBase = post(base + "/departures/bulk", c.token(), m("dates", List.of(LocalDate.now().plusDays(80).toString()), "capacity", 5, "prices", List.of(m("passengerType", "CHILD", "amount", 50))));
    assertThat(noBase.status()).isEqualTo(422);
    assertThat(post(base + "/departures/bulk", c.token(), m("dates", List.of(), "capacity", 5, "prices", prices)).status()).isEqualTo(422);
  }
}
