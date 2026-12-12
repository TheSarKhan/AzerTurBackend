package online.aztrip;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import online.aztrip.support.MarketIT;
import org.junit.jupiter.api.Test;

/** Company approval -> listing approval -> search -> booking -> confirmation -> payment -> completion -> commission. */
class FlowIT extends MarketIT {

  @Test
  void fullMarketplaceFlow() {
    Company c = approvedCompany("Qafqaz Tur", "1234567890");
    String tourId = publishedTour(c, "Qəbələdə təbiət və dağ mənzərələri", 10, "qebele");
    String slug = get("/api/v1/business/tours/" + tourId, c.token()).get("$.slug");

    // ---- public search ----
    var search = get("/api/v1/public/tours?q=qebele&sort=price_asc", null);
    assertThat(search.status()).isEqualTo(200);
    assertThat((Integer) search.get("$.totalElements")).isGreaterThanOrEqualTo(1);
    assertThat((String) search.get("$.items[0].slug")).isEqualTo(slug);
    assertThat(new BigDecimal(search.get("$.items[0].price").toString())).isEqualByComparingTo("180.00"); // 200 - 10%
    assertThat(get("/api/v1/public/tours?q=yoxdur-belə-tur", null).<Integer>get("$.totalElements")).isEqualTo(0);
    assertThat(get("/api/v1/public/tours?travelers=11", null).<Integer>get("$.totalElements")).isEqualTo(0);
    assertThat(get("/api/v1/public/tours?budgetMax=100", null).<Integer>get("$.totalElements")).isEqualTo(0);

    var detail = get("/api/v1/public/tours/" + slug, null);
    assertThat(detail.status()).isEqualTo(200);
    String depId = detail.get("$.departures[0].id");
    assertThat((Integer) detail.get("$.seatsAvailable")).isEqualTo(10);

    var quote = post("/api/v1/public/tours/" + slug + "/quote", null, m("departureId", depId, "adults", 2, "children", 1, "infants", 1));
    assertThat(quote.status()).isEqualTo(200);
    assertThat(new BigDecimal(quote.get("$.total").toString())).isEqualByComparingTo("468.00"); // (400 + 120) - 10%
    assertThat((Integer) quote.get("$.seats")).isEqualTo(3);

    // ---- booking (idempotent) ----
    Map<String, Object> body = m("tourId", tourId, "departureId", depId, "adults", 2, "children", 1, "infants", 1, "acceptTerms", true,
        "contact", m("name", "Əli Məmmədov", "phone", "050 111 22 33", "email", "ali@example.com"), "note", "Pəncərə kənarı");
    var noTerms = post("/api/v1/public/bookings", customerToken(), m("tourId", tourId, "departureId", depId, "adults", 1, "acceptTerms", false, "contact", m("name", "X", "phone", "0501112233")));
    assertThat(noTerms.status()).as(noTerms.body()).isEqualTo(422);
    var first = callWithKey(body, "key-1");
    assertThat(first.status()).isEqualTo(201);
    String code = first.get("$.code");
    assertThat((String) first.get("$.status")).isEqualTo("NEW");
    var retry = callWithKey(body, "key-1");
    assertThat(retry.status()).isEqualTo(201);
    assertThat((String) retry.get("$.code")).isEqualTo(code);
    assertThat(jdbc.sql("SELECT count(*) FROM bookings WHERE company_id = :c").param("c", UUID.fromString(c.companyId())).query(Long.class).single()).isEqualTo(1L);
    // a request still waiting for the company takes no seats
    assertThat(get("/api/v1/public/tours/" + slug, null).<Integer>get("$.seatsAvailable")).isEqualTo(10);

    // ---- company handles it ----
    var list = get("/api/v1/business/bookings?q=" + code, c.token());
    assertThat((Integer) list.get("$.totalElements")).isEqualTo(1);
    String bookingId = list.get("$.items[0].id");
    var det = get("/api/v1/business/bookings/" + bookingId, c.token());
    assertThat((String) det.get("$.source")).isEqualTo("MARKETPLACE");
    assertThat(new BigDecimal(det.get("$.total").toString())).isEqualByComparingTo("468.00");
    assertThat((Integer) get("/api/v1/business/customers?q=ali", c.token()).get("$.totalElements")).isEqualTo(1);

    assertThat(post("/api/v1/business/bookings/" + bookingId + "/actions", c.token(), m("action", "REJECT")).status()).isEqualTo(422);
    var conf = post("/api/v1/business/bookings/" + bookingId + "/actions", c.token(), m("action", "CONFIRM"));
    assertThat(conf.status()).isEqualTo(200);
    assertThat((String) conf.get("$.status")).isEqualTo("CONFIRMED");
    assertThat(get("/api/v1/public/tours/" + slug, null).<Integer>get("$.seatsAvailable")).isEqualTo(7);
    assertThat(post("/api/v1/business/bookings/" + bookingId + "/actions", c.token(), m("action", "CONFIRM")).status()).isEqualTo(409);

    assertThat(post("/api/v1/business/bookings/" + bookingId + "/payments", c.token(), m("amount", 500, "method", "CASH")).status()).isEqualTo(422); // overpayment
    var p1 = post("/api/v1/business/bookings/" + bookingId + "/payments", c.token(), m("amount", 200, "method", "CASH", "reference", "kassa-1"));
    assertThat(p1.status()).isEqualTo(201);
    assertThat((String) p1.get("$.paymentStatus")).isEqualTo("PARTIALLY_PAID");
    var p2 = post("/api/v1/business/bookings/" + bookingId + "/payments", c.token(), m("amount", 268, "method", "BANK_TRANSFER"));
    assertThat((String) p2.get("$.paymentStatus")).isEqualTo("PAID");

    var done = post("/api/v1/business/bookings/" + bookingId + "/actions", c.token(), m("action", "COMPLETE"));
    assertThat((String) done.get("$.status")).isEqualTo("COMPLETED");
    var rec = jdbc.sql("SELECT status, amount, percent FROM commission_records WHERE booking_id = :b").param("b", UUID.fromString(bookingId)).query((rs, n) -> new Object[] {rs.getString(1), rs.getBigDecimal(2), rs.getBigDecimal(3)}).single();
    assertThat(rec[0]).isEqualTo("ACCRUED");
    assertThat((BigDecimal) rec[2]).isEqualByComparingTo("15");
    assertThat((BigDecimal) rec[1]).isEqualByComparingTo("70.20"); // 15% of 468.00

    // ---- tracking needs the code AND a matching contact ----
    assertThat(post("/api/v1/public/bookings/track", customerToken(), m("code", code, "contact", "0501112233")).status()).isEqualTo(200);
    assertThat(post("/api/v1/public/bookings/track", customerToken(), m("code", code, "contact", "ali@example.com")).status()).isEqualTo(200);
    assertThat(post("/api/v1/public/bookings/track", customerToken(), m("code", code, "contact", "0509999999")).status()).isEqualTo(404);

    // ---- another company can never see it ----
    Company other = approvedCompany("Xəzər Səyahət", "9876543210");
    assertThat(get("/api/v1/business/bookings/" + bookingId, other.token()).status()).isEqualTo(404);
    assertThat(get("/api/v1/business/tours/" + tourId, other.token()).status()).isEqualTo(404);
    assertThat((Integer) get("/api/v1/business/bookings", other.token()).get("$.totalElements")).isEqualTo(0);
    assertThat(post("/api/v1/business/bookings/" + bookingId + "/payments", other.token(), m("amount", 1, "method", "CASH")).status()).isEqualTo(404);
  }

  private String keyCustomer;

  private Res callWithKey(Map<String, Object> body, String key) {
    if (keyCustomer == null) keyCustomer = customerToken();
    try {
      var b = org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/v1/public/bookings").header("Idempotency-Key", key).header("Authorization", "Bearer " + keyCustomer).contentType("application/json").content(toJson(body));
      var r = mvc.perform(b).andReturn();
      return new Res(r.getResponse().getStatus(), r.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8));
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  @Test
  void concurrentBookingsNeverOversellTheLastSeats() throws Exception {
    Company c = approvedCompany("Şəki Tur", "5555555555");
    String tourId = publishedTour(c, "Şəkidə xan sarayı turu", 3, "seki");
    String slug = get("/api/v1/business/tours/" + tourId, c.token()).get("$.slug");
    String depId = get("/api/v1/public/tours/" + slug, null).get("$.departures[0].id");

    // every request is accepted while seats are free; the race is over confirming them
    int attempts = 12;
    List<String> ids = new ArrayList<>();
    for (int i = 0; i < attempts; i++) {
      var r = post("/api/v1/public/bookings", customerToken(), m("tourId", tourId, "departureId", depId, "adults", 1, "acceptTerms", true, "contact", m("name", "Müştəri Test", "phone", "05011100" + String.format("%02d", i))));
      assertThat(r.status()).as(r.body()).isEqualTo(201);
      ids.add(get("/api/v1/business/bookings?q=" + r.<String>get("$.code"), c.token()).get("$.items[0].id"));
    }
    ExecutorService pool = Executors.newFixedThreadPool(attempts);
    CountDownLatch start = new CountDownLatch(1);
    AtomicInteger ok = new AtomicInteger();
    AtomicInteger full = new AtomicInteger();
    List<Future<?>> futures = new ArrayList<>();
    for (String bookingId : ids) {
      futures.add(pool.submit(() -> {
        start.await();
        var r = post("/api/v1/business/bookings/" + bookingId + "/actions", c.token(), m("action", "CONFIRM"));
        if (r.status() == 200) ok.incrementAndGet();
        else if (r.status() == 409 && "NOT_ENOUGH_SEATS".equals(r.<String>get("$.code"))) full.incrementAndGet();
        else System.out.println("UNEXPECTED " + r.status() + " " + r.body());
        return null;
      }));
    }
    start.countDown();
    for (Future<?> f : futures) f.get(60, TimeUnit.SECONDS);
    pool.shutdown();

    assertThat(ok.get()).isEqualTo(3);
    assertThat(full.get()).isEqualTo(attempts - 3);
    var d = jdbc.sql("SELECT held, confirmed, capacity FROM tour_departures WHERE id = :d").param("d", UUID.fromString(depId)).query((rs, n) -> new int[] {rs.getInt(1), rs.getInt(2), rs.getInt(3)}).single();
    assertThat(d[0] + d[1]).isEqualTo(3);
    assertThat(get("/api/v1/business/tours/" + tourId, c.token()).<String>get("$.status")).isEqualTo("SOLD_OUT");
    assertThat(get("/api/v1/public/tours?q=xan sarayı", null).<Integer>get("$.totalElements")).isEqualTo(0); // sold out leaves search
  }
}
