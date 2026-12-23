package online.aztrip;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import online.aztrip.support.MarketIT;
import org.junit.jupiter.api.Test;

class TicketIT extends MarketIT {
  private String confirmedBooking(Company c, String tour, int adults, String phone) {
    String slug = get("/api/v1/business/tours/" + tour, c.token()).get("$.slug");
    String depId = get("/api/v1/public/tours/" + slug, null).get("$.departures[0].id");
    var r = post("/api/v1/public/bookings", customerToken(), m("tourId", tour, "departureId", depId, "adults", adults, "acceptTerms", true, "contact", m("name", "Bilet Sahibi", "phone", phone, "email", phone + "@example.com")));
    assertThat(r.status()).isEqualTo(201);
    String id = get("/api/v1/business/bookings?q=" + r.get("$.code"), c.token()).get("$.items[0].id");
    var before = get("/api/v1/business/tickets/booking/" + id, c.token());
    assertThat(before.status()).as(before.toString()).isEqualTo(200);
    assertThat(before.<List<?>>get("$.tickets")).isEmpty(); // nothing before the company confirms
    assertThat(post("/api/v1/business/bookings/" + id + "/actions", c.token(), m("action", "CONFIRM")).status()).isEqualTo(200);
    return id;
  }

  @Test
  void confirmingIssuesOneTicketPerPersonAndTheDoorScannerAcceptsEachOnce() {
    Company c = approvedCompany("Bilet Tur", "7000000001");
    String tour = publishedTour(c, "Gəncə turu üçün biletlər", 10, "baki");
    String id = confirmedBooking(c, tour, 3, "0501119001");

    var list = get("/api/v1/business/tickets/booking/" + id, c.token());
    assertThat(list.<List<?>>get("$.tickets")).hasSize(3);
    assertThat(list.<Integer>get("$.active")).isEqualTo(3);
    String key = list.get("$.key");
    String code = list.get("$.tickets[0].code");
    assertThat(code).hasSize(22);
    assertThat(jdbc.sql("SELECT count(*) FROM email_outbox WHERE to_email = '0501119001@example.com' AND body LIKE '%/tickets/" + key + "%'").query(Integer.class).single()).isEqualTo(1);
    // confirming again or re-issuing creates nothing more
    assertThat(post("/api/v1/business/tickets/booking/" + id + "/issue", c.token(), m()).<List<?>>get("$.tickets")).hasSize(3);

    // holder pages: the set shows every QR, a single ticket shows only itself
    assertThat(get("/api/v1/public/tickets/sets/" + key, null).<List<?>>get("$.tickets")).hasSize(3);
    var single = get("/api/v1/public/tickets/" + code, null);
    assertThat((String) single.get("$.status")).isEqualTo("ISSUED");
    assertThat(single.toString()).doesNotContain("tickets").doesNotContain("contactName");
    assertThat(get("/api/v1/public/tickets/doesnotexist0000000", null).status()).isEqualTo(404);

    // the QR is a link; the scanner reads the code out of it
    var first = post("/api/v1/business/tickets/scan", c.token(), m("code", "https://aztrip.online/t/" + code));
    assertThat((String) first.get("$.result")).isEqualTo("OK");
    assertThat(first.<Integer>get("$.ticket.bookingUsed")).isEqualTo(1);
    assertThat(first.<Integer>get("$.ticket.bookingTotal")).isEqualTo(3);
    var again = post("/api/v1/business/tickets/scan", c.token(), m("code", code));
    assertThat((String) again.get("$.result")).isEqualTo("ALREADY_USED");
    assertThat((String) get("/api/v1/public/tickets/" + code, null).get("$.status")).isEqualTo("USED");

    // another company cannot use it, and garbage is rejected without leaking anything
    Company other = approvedCompany("Başqa Tur", "7000000002");
    assertThat((String) post("/api/v1/business/tickets/scan", other.token(), m("code", code)).get("$.result")).isEqualTo("NOT_FOUND");
    assertThat((String) post("/api/v1/business/tickets/scan", c.token(), m("code", "hello")).get("$.result")).isEqualTo("NOT_FOUND");
    assertThat(get("/api/v1/business/tickets/booking/" + id, other.token()).status()).isEqualTo(404);

    // a mistaken scan can be undone, then the ticket works once more
    String ticketId = list.get("$.tickets[0].id");
    assertThat(post("/api/v1/business/tickets/" + ticketId + "/undo", c.token(), m()).status()).isEqualTo(204);
    assertThat((String) post("/api/v1/business/tickets/scan", c.token(), m("code", code)).get("$.result")).isEqualTo("OK");

    var log = get("/api/v1/business/tickets/scans", c.token());
    assertThat(log.<List<?>>get("$")).hasSize(4);
  }

  @Test
  void cancellingTheBookingVoidsItsUnusedTickets() {
    Company c = approvedCompany("Ləğv Tur", "7000000003");
    String tour = publishedTour(c, "Şəki turu biletləri", 10, "baki");
    String id = confirmedBooking(c, tour, 2, "0501119002");
    var list = get("/api/v1/business/tickets/booking/" + id, c.token());
    String used = list.get("$.tickets[0].code");
    String unused = list.get("$.tickets[1].code");
    assertThat((String) post("/api/v1/business/tickets/scan", c.token(), m("code", used)).get("$.result")).isEqualTo("OK");

    assertThat(post("/api/v1/business/bookings/" + id + "/actions", c.token(), m("action", "CANCEL", "reason", "Test")).status()).isEqualTo(200);
    assertThat((String) post("/api/v1/business/tickets/scan", c.token(), m("code", unused)).get("$.result")).isEqualTo("VOID");
    assertThat((String) get("/api/v1/public/tickets/" + unused, null).get("$.status")).isEqualTo("VOID");
    assertThat(get("/api/v1/business/tickets/booking/" + id, c.token()).<Integer>get("$.active")).isEqualTo(1); // the visit already made stays on record
  }

  @Test
  void doorStaffRoleOnlyScans() {
    Company c = approvedCompany("Giriş Tur", "7000000004");
    String perms = jdbc.sql("SELECT string_agg(rp.permission_code, ',' ORDER BY rp.permission_code) FROM roles r JOIN role_permissions rp ON rp.role_id = r.id WHERE r.company_id = :c AND r.code = 'CHECKIN'")
        .param("c", java.util.UUID.fromString(c.companyId())).query(String.class).single();
    assertThat(perms).isEqualTo("notifications.view,tickets.scan");
    assertThat(get("/api/v1/business/tickets/scans", c.token()).status()).isEqualTo(200);
  }
}
