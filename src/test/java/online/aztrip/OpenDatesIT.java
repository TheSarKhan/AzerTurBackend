package online.aztrip;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import online.aztrip.jobs.ScheduledJobs;
import online.aztrip.support.MarketIT;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** A service without fixed dates: the company lists its price once, customers send a request with an optional preferred day. */
class OpenDatesIT extends MarketIT {
  @Autowired ScheduledJobs jobs;

  private String datelessTour(Company c, String title, String citySlug) {
    var created = post("/api/v1/business/tours", c.token(), m("title", title, "categoryId", categoryId("DOMESTIC_TOUR"), "description",
        "Şənbə, Bazar və bayram günlərində keçirilən 1 günlük tur. Qiymətə nəqliyyat və bələdçi daxildir.", "countryId", countryOfCity(citySlug), "cityId", cityId(citySlug), "durationDays", 1, "durationNights", 0,
        "currency", "AZN", "priceMode", "PER_PERSON", "paymentTerms", "Ödəniş birbaşa şirkətə edilir", "cancellationTerms", "Gün əvvəl ləğv pulsuzdur"));
    assertThat(created.status()).isEqualTo(201);
    String id = created.get("$.id");
    String base = "/api/v1/business/tours/" + id;
    var png = upload(c.token(), "TOUR_MEDIA", PNG, "cover.png");
    assertThat(put(base + "/media", c.token(), List.of(m("fileId", png.get("$.id"), "alt", "Mənzərə"))).status()).isEqualTo(200);
    assertThat(put(base + "/itinerary", c.token(), List.of(m("dayNumber", 1, "title", "Səyahət"))).status()).isEqualTo(200);

    // without any date or price the tour cannot be sent for review
    assertThat(post(base + "/submit", c.token(), null).status()).isEqualTo(422);

    // a standing price without a date is enough
    var dep = post(base + "/departures", c.token(), m("capacity", 0, "prices", List.of(m("passengerType", "ADULT", "amount", 25), m("passengerType", "CHILD", "amount", 20))));
    assertThat(dep.status()).isEqualTo(201);
    assertThat(post(base + "/departures", c.token(), m("capacity", 0, "prices", List.of(m("passengerType", "ADULT", "amount", 30)))).status()).isEqualTo(409); // only one standing price list
    assertThat(post(base + "/submit", c.token(), null).status()).isEqualTo(200);
    String admin = adminToken();
    List<Map<String, Object>> items = get("/api/v1/admin/moderation?status=PENDING", admin).get("$.items");
    String reqId = (String) items.stream().filter(i -> id.equals(i.get("tourId"))).findFirst().orElseThrow().get("id");
    assertThat(post("/api/v1/admin/moderation/" + reqId + "/decision", admin, m("decision", "APPROVE")).status()).isEqualTo(200);
    assertThat(get(base, c.token()).<String>get("$.status")).isEqualTo("PUBLISHED");
    return id;
  }

  @Test
  void aDatelessServiceIsPublishedSearchableAndBookableWithAPreferredDay() {
    Company c = approvedCompany("Açıq Tarix Tur", "8100000001");
    String id = datelessTour(c, "Hər gün Qəbələ turu", "baki");
    String slug = get("/api/v1/business/tours/" + id, c.token()).get("$.slug");

    // it stays live even though no date will ever pass
    jobs.dailyLifecycle();
    assertThat(get("/api/v1/business/tours/" + id, c.token()).<String>get("$.status")).isEqualTo("PUBLISHED");

    var detail = get("/api/v1/public/tours/" + slug, null);
    assertThat(detail.<List<?>>get("$.departures")).hasSize(1);
    assertThat(detail.<Object>get("$.departures[0].departureDate")).isNull();
    String depId = detail.get("$.departures[0].id");
    assertThat(detail.<Object>get("$.price").toString()).startsWith("25");

    // any dates and any party size find it
    String from = LocalDate.now().plusDays(5).toString();
    String to = LocalDate.now().plusDays(9).toString();
    var found = get("/api/v1/public/tours?dateFrom=" + from + "&dateTo=" + to + "&travelers=30", null);
    List<Map<String, Object>> cards = found.get("$.items");
    assertThat(cards.stream().anyMatch(x -> slug.equals(x.get("slug")))).isTrue();

    // the customer asks for a day; a past day is refused
    String preferred = LocalDate.now().plusDays(7).toString();
    var past = post("/api/v1/public/bookings", customerToken(), m("tourId", id, "departureId", depId, "adults", 2, "children", 1, "acceptTerms", true, "preferredDate", LocalDate.now().minusDays(1).toString(), "preferredEndDate", LocalDate.now().plusDays(8).toString(),
        "contact", m("name", "Müştəri", "phone", "0501110111", "email", "musteri111@example.com")));
    assertThat(past.status()).isEqualTo(422);
    var ok = post("/api/v1/public/bookings", customerToken(), m("tourId", id, "departureId", depId, "adults", 2, "children", 1, "acceptTerms", true, "preferredDate", preferred, "preferredEndDate", LocalDate.now().plusDays(8).toString(),
        "contact", m("name", "Müştəri", "phone", "0501110112", "email", "musteri112@example.com")));
    assertThat(ok.status()).as(ok.toString()).isEqualTo(201);
    String code = ok.get("$.code");
    String bookingId = get("/api/v1/business/bookings?q=" + code, c.token()).get("$.items[0].id");
    var booking = get("/api/v1/business/bookings/" + bookingId, c.token());
    assertThat((String) booking.get("$.status")).isEqualTo("NEW");
    assertThat((String) booking.get("$.serviceDate")).isEqualTo(preferred);
    var noEnd = post("/api/v1/public/bookings", customerToken(), m("tourId", id, "departureId", depId, "adults", 2, "children", 1, "acceptTerms", true, "preferredDate", preferred,
        "contact", m("name", "Müştəri", "phone", "0501110113", "email", "musteri113@example.com")));
    assertThat(noEnd.status()).isEqualTo(422);
    assertThat(booking.<Object>get("$.total").toString()).startsWith("70"); // 2 x 25 + 1 x 20

    // both days are required, and nothing is counted against seats
    var noDay = post("/api/v1/public/bookings", customerToken(), m("tourId", id, "departureId", depId, "adults", 8, "acceptTerms", true, "preferredDate", LocalDate.now().plusDays(10).toString(), "preferredEndDate", LocalDate.now().plusDays(11).toString(), "contact", m("name", "Qrup", "phone", "0501110113", "email", "qrup113@example.com")));
    assertThat(noDay.status()).isEqualTo(201);

    // the company confirms; the usual process follows
    assertThat(post("/api/v1/business/bookings/" + bookingId + "/actions", c.token(), m("action", "CONFIRM")).status()).isEqualTo(200);
    assertThat(get("/api/v1/business/bookings/" + bookingId, c.token()).<String>get("$.status")).isEqualTo("CONFIRMED");
    assertThat(get("/api/v1/business/tickets/booking/" + bookingId, c.token()).<List<?>>get("$.tickets")).hasSize(3);
    assertThat(get("/api/v1/business/tours/" + id, c.token()).<String>get("$.status")).isEqualTo("PUBLISHED");
  }

  @Test
  void aDatedDepartureAndTheStandingPriceListStayDistinct() {
    Company c = approvedCompany("Qarışıq Tur", "8100000002");
    String id = publishedTour(c, "Şəki turu tarixli", 10, "baki");
    String base = "/api/v1/business/tours/" + id;
    var dated = get(base, c.token());
    String datedId = dated.get("$.departures[0].id");
    // a dated departure cannot be turned into a dateless one
    assertThat(put(base + "/departures/" + datedId, c.token(), m("capacity", 10, "prices", List.of(m("passengerType", "ADULT", "amount", 200)))).status()).isEqualTo(422);
    // but the same tour can offer both
    assertThat(post(base + "/departures", c.token(), m("capacity", 0, "prices", List.of(m("passengerType", "ADULT", "amount", 210)))).status()).isEqualTo(201);
    var after = get(base, c.token());
    assertThat(after.<List<?>>get("$.departures")).hasSize(2);
    assertThat(after.<Object>get("$.departures[0].departureDate")).isNull(); // the standing price list is listed first
  }
}
