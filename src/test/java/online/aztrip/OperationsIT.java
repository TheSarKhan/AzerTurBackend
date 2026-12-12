package online.aztrip;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import online.aztrip.jobs.ScheduledJobs;
import online.aztrip.support.MarketIT;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class OperationsIT extends MarketIT {
  @Autowired ScheduledJobs jobs;

  private String book(String tourId, String depId, int adults, String phone) {
    var r = post("/api/v1/public/bookings", customerToken(), m("tourId", tourId, "departureId", depId, "adults", adults, "acceptTerms", true, "contact", m("name", "Müştəri", "phone", phone, "email", phone + "@example.com")));
    assertThat(r.status()).isEqualTo(201);
    return r.get("$.code");
  }

  @Test
  void unconfirmedRequestsExpireAndReleaseTheirSeats() {
    Company c = approvedCompany("Qobustan Ekspedisiya", "4444444444");
    String tourId = publishedTour(c, "Qobustan və palçıq vulkanları", 4, "baki");
    String slug = get("/api/v1/business/tours/" + tourId, c.token()).get("$.slug");
    String depId = get("/api/v1/public/tours/" + slug, null).get("$.departures[0].id");
    String code = book(tourId, depId, 3, "0501110001");
    assertThat(get("/api/v1/public/tours/" + slug, null).<Integer>get("$.seatsAvailable")).isEqualTo(4);

    jdbc.sql("UPDATE bookings SET hold_expires_at = now() - interval '1 minute' WHERE code = :c").param("c", code).update();
    jobs.expireBookingHolds();

    var track = post("/api/v1/public/bookings/track", customerToken(), m("code", code, "contact", "0501110001"));
    assertThat((String) track.get("$.status")).isEqualTo("EXPIRED");
    assertThat(get("/api/v1/public/tours/" + slug, null).<Integer>get("$.seatsAvailable")).isEqualTo(4);
    assertThat(jdbc.sql("SELECT cr.status FROM commission_records cr JOIN bookings b ON b.id = cr.booking_id WHERE b.code = :c").param("c", code).query(String.class).single()).isEqualTo("REVERSED");
    // an expired request cannot be confirmed afterwards
    String bookingId = get("/api/v1/business/bookings?q=" + code, c.token()).get("$.items[0].id");
    assertThat(post("/api/v1/business/bookings/" + bookingId + "/actions", c.token(), m("action", "CONFIRM")).status()).isEqualTo(409);
  }

  @Test
  void cancellingReleasesSeatsAndRefundsFollowTheMoney() {
    Company c = approvedCompany("Şamaxı Turizm", "5555000011");
    String tourId = publishedTour(c, "Şamaxı və Lahıc turu", 6, "samaxi");
    String slug = get("/api/v1/business/tours/" + tourId, c.token()).get("$.slug");
    String depId = get("/api/v1/public/tours/" + slug, null).get("$.departures[0].id");
    String code = book(tourId, depId, 2, "0501110002");
    String id = get("/api/v1/business/bookings?q=" + code, c.token()).get("$.items[0].id");
    post("/api/v1/business/bookings/" + id + "/actions", c.token(), m("action", "CONFIRM"));
    assertThat(post("/api/v1/business/bookings/" + id + "/payments", c.token(), m("amount", 360, "method", "CASH")).<String>get("$.paymentStatus")).isEqualTo("PAID");

    var cancelled = post("/api/v1/business/bookings/" + id + "/actions", c.token(), m("action", "CANCEL", "reason", "Müştəri imtina etdi"));
    assertThat((String) cancelled.get("$.status")).isEqualTo("CANCELLED");
    assertThat((String) cancelled.get("$.paymentStatus")).isEqualTo("REFUND_PENDING"); // money is owed back
    assertThat(get("/api/v1/public/tours/" + slug, null).<Integer>get("$.seatsAvailable")).isEqualTo(6);
    assertThat(post("/api/v1/business/bookings/" + id + "/refunds", c.token(), m("amount", 400, "reason", "x")).status()).isEqualTo(422);
    var refund = post("/api/v1/business/bookings/" + id + "/refunds", c.token(), m("amount", 360, "reason", "Tam qaytarma"));
    assertThat(refund.status()).isEqualTo(201);
    String refundId = refund.get("$.refunds[0].id");
    var done = post("/api/v1/business/bookings/" + id + "/refunds/" + refundId + "/complete", c.token(), m("method", "BANK_TRANSFER"));
    assertThat((String) done.get("$.paymentStatus")).isEqualTo("REFUNDED");
    assertThat(jdbc.sql("SELECT cr.status FROM commission_records cr JOIN bookings b ON b.id = cr.booking_id WHERE b.code = :c").param("c", code).query(String.class).single()).isEqualTo("REVERSED");
  }

  @Test
  void commissionSettlementFromAccrualToPayment() {
    Company c = approvedCompany("Lənkəran Yolu", "6666000022");
    String tourId = publishedTour(c, "Lənkəran çay plantasiyaları", 6, "lenkeran");
    String slug = get("/api/v1/business/tours/" + tourId, c.token()).get("$.slug");
    String depId = get("/api/v1/public/tours/" + slug, null).get("$.departures[0].id");
    String admin = adminToken();

    // a company specific rule beats the 15% default
    assertThat(post("/api/v1/admin/commission/rules", admin, m("companyId", c.companyId(), "percent", 10)).status()).isEqualTo(201);
    assertThat(get("/api/v1/admin/commission/preview?companyId=" + c.companyId(), admin).<Object>get("$.percent").toString()).startsWith("10");

    String code = book(tourId, depId, 2, "0501110003");
    String id = get("/api/v1/business/bookings?q=" + code, c.token()).get("$.items[0].id");
    post("/api/v1/business/bookings/" + id + "/actions", c.token(), m("action", "CONFIRM"));
    var early = post("/api/v1/business/bookings/" + id + "/actions", c.token(), m("action", "COMPLETE"));
    assertThat((String) early.get("$.code")).isEqualTo("PAYMENT_REQUIRED");
    post("/api/v1/business/bookings/" + id + "/payments", c.token(), m("amount", 360, "method", "CASH"));
    post("/api/v1/business/bookings/" + id + "/actions", c.token(), m("action", "COMPLETE"));
    var commission = jdbc.sql("SELECT cr.amount, cr.status FROM commission_records cr JOIN bookings b ON b.id = cr.booking_id WHERE b.code = :c").param("c", code).query((rs, n) -> new Object[] {rs.getBigDecimal(1), rs.getString(2)}).single();
    assertThat((BigDecimal) commission[0]).isEqualByComparingTo("36.00"); // 10% of 360
    assertThat(commission[1]).isEqualTo("ACCRUED");

    var gen = post("/api/v1/admin/settlements/generate", admin, m("periodStart", LocalDate.now().minusDays(1).toString(), "periodEnd", LocalDate.now().toString(), "companyId", c.companyId()));
    assertThat(gen.status()).isEqualTo(200);
    String sid = gen.get("$[0].id");
    assertThat(post("/api/v1/admin/settlements/" + sid + "/payments", admin, m("amount", 10)).status()).isEqualTo(409); // not issued yet
    assertThat(post("/api/v1/admin/settlements/" + sid + "/issue", admin, null).status()).isEqualTo(200);
    assertThat((Integer) get("/api/v1/business/finance/settlements", c.token()).get("$.totalElements")).isEqualTo(1);
    var part = post("/api/v1/admin/settlements/" + sid + "/payments", admin, m("amount", 20, "reference", "bank-1"));
    assertThat((String) part.get("$.settlement.status")).isEqualTo("PARTIALLY_PAID");
    assertThat(post("/api/v1/admin/settlements/" + sid + "/payments", admin, m("amount", 50)).status()).isEqualTo(422); // more than owed
    var full = post("/api/v1/admin/settlements/" + sid + "/payments", admin, m("amount", 16));
    assertThat((String) full.get("$.settlement.status")).isEqualTo("PAID");
    assertThat(jdbc.sql("SELECT cr.status FROM commission_records cr JOIN bookings b ON b.id = cr.booking_id WHERE b.code = :c").param("c", code).query(String.class).single()).isEqualTo("PAID");

    var summary = get("/api/v1/business/finance/summary", c.token());
    assertThat(summary.status()).isEqualTo(200);
    var dash = get("/api/v1/business/dashboard", c.token());
    assertThat(dash.status()).isEqualTo(200);
    assertThat((Integer) dash.get("$.bookings")).isEqualTo(1);
  }

  @Test
  void permissionsAreEnforcedAndRolesCannotEscalate() {
    Company c = approvedCompany("Naxçıvan Tur", "7777000033");
    var roles = get("/api/v1/business/roles", c.token());
    assertThat(roles.status()).isEqualTo(200);
    String accountantRole = roles.<List<Map<String, Object>>>get("$").stream().filter(r -> "ACCOUNTANT".equals(r.get("code"))).findFirst().orElseThrow().get("id").toString();
    String ownerRole = roles.<List<Map<String, Object>>>get("$").stream().filter(r -> "OWNER".equals(r.get("code"))).findFirst().orElseThrow().get("id").toString();

    assertThat(post("/api/v1/business/employees", c.token(), m("email", "owner2@example.com", "fullName", "Y", "roleId", ownerRole)).status()).isEqualTo(422); // owner role is reserved
    var invited = post("/api/v1/business/employees", c.token(), m("email", "muhasib@example.com", "fullName", "Mühasib Əliyev", "roleId", accountantRole, "jobTitle", "Baş mühasib"));
    assertThat(invited.status()).isEqualTo(201);
    assertThat((String) invited.get("$.status")).isEqualTo("INVITED");
    // the invitation e-mail carries a one-time link
    String token = jdbc.sql("SELECT body FROM email_outbox WHERE to_email = 'muhasib@example.com' ORDER BY created_at DESC LIMIT 1").query(String.class).single();
    token = token.substring(token.indexOf("token=") + 6).split("\\s")[0];
    var accepted = post("/api/v1/business/auth/accept-invite", null, m("token", token, "password", "Muhasib123"));
    assertThat(accepted.status()).isEqualTo(200);
    String acc = accepted.get("$.accessToken");
    assertThat(post("/api/v1/business/auth/accept-invite", null, m("token", token, "password", "Muhasib123")).status()).isEqualTo(400); // single use

    assertThat(get("/api/v1/business/finance/summary", acc).status()).isEqualTo(200);
    assertThat(get("/api/v1/business/bookings", acc).status()).isEqualTo(200);
    assertThat(post("/api/v1/business/tours", acc, m("title", "x", "categoryId", categoryId("DOMESTIC_TOUR"), "currency", "AZN")).status()).isEqualTo(403);
    assertThat(get("/api/v1/business/leads", acc).status()).isEqualTo(403);
    assertThat(post("/api/v1/business/roles", acc, m("name", "Hack", "permissions", List.of("finance.view"))).status()).isEqualTo(403);
    assertThat(get("/api/v1/admin/companies", acc).status()).isEqualTo(403);

    // a manager may create roles but never grant a permission they do not hold
    String managerRole = roles.<List<Map<String, Object>>>get("$").stream().filter(r -> "MANAGER".equals(r.get("code"))).findFirst().orElseThrow().get("id").toString();
    var mgr = post("/api/v1/business/employees", c.token(), m("email", "menecer@example.com", "fullName", "Menecer", "roleId", managerRole));
    assertThat(mgr.status()).isEqualTo(201);
    String t2 = jdbc.sql("SELECT body FROM email_outbox WHERE to_email = 'menecer@example.com' ORDER BY created_at DESC LIMIT 1").query(String.class).single();
    t2 = t2.substring(t2.indexOf("token=") + 6).split("\\s")[0];
    String mtoken = post("/api/v1/business/auth/accept-invite", null, m("token", t2, "password", "Menecer123")).get("$.accessToken");
    assertThat(post("/api/v1/business/roles", mtoken, m("name", "Eskalasiya", "permissions", List.of("roles.manage"))).status()).isEqualTo(403);

    // disabling a member cuts access immediately
    String memberId = invited.get("$.id");
    assertThat(patch("/api/v1/business/employees/" + memberId, c.token(), m("status", "DISABLED")).status()).isEqualTo(200);
    assertThat(get("/api/v1/business/finance/summary", acc).status()).isEqualTo(401);
  }

  @Test
  void listsAreBoundedAndSortingIsWhitelisted() {
    assertThat(get("/api/v1/public/tours?size=100000&page=0", null).<Integer>get("$.size")).isEqualTo(100);
    assertThat(get("/api/v1/public/tours?sort=1;DROP TABLE tours", null).status()).isEqualTo(200);
    Company c = approvedCompany("Sınaq Bölgə", "8888000044");
    assertThat(get("/api/v1/business/bookings?sort=createdAt;DROP TABLE bookings,desc&size=5", c.token()).status()).isEqualTo(200);
    assertThat(jdbc.sql("SELECT count(*) FROM tours").query(Long.class).single()).isGreaterThanOrEqualTo(0L); // table still there
    assertThat(get("/api/v1/admin/bookings?source=PHONE", adminToken()).status()).isEqualTo(200); // super admin may audit private channels
  }
}
