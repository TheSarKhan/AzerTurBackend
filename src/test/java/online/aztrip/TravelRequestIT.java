package online.aztrip;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.*;
import online.aztrip.support.MarketIT;
import org.junit.jupiter.api.Test;

class TravelRequestIT extends MarketIT {

  @Test
  void requestOfferSelectionCreatesBookingAndSharesContactOnlyWithTheChosenCompany() {
    String customer = customerToken();
    Company a = approvedCompany("Bosfor Tur", "1111111111");
    Company b = approvedCompany("Antalya Yolları", "2222222222");
    // The request goes to at most 10 randomly ordered companies and every IT adds companies to the one shared database,
    // so without this the two companies above would sometimes miss the draw.
    jdbc.sql("UPDATE system_config SET value = '1000' WHERE key = 'travel_request.max_companies'").update();

    assertThat(post("/api/v1/public/travel-requests", null, m("categoryId", categoryId("VISA"), "destinationText", "Almaniya", "adults", 1, "contactName", "Qonaq", "contactPhone", "0501112233", "consentShare", true)).status()).isEqualTo(401); // no guest requests
    var created = post("/api/v1/public/travel-requests", customer, m("categoryId", categoryId("INTERNATIONAL_TOUR"), "destinationCityId", cityId("istanbul"), "destinationCountryId", countryOfCity("istanbul"),
        "dateFrom", LocalDate.now().plusDays(40).toString(), "dateTo", LocalDate.now().plusDays(45).toString(), "adults", 2, "children", 1, "budgetMax", 1500, "currency", "USD",
        "contactName", "Leyla Həsənova", "contactPhone", "055 777 88 99", "contactEmail", "leyla@example.com", "consentShare", true));
    assertThat(created.status()).isEqualTo(201);
    String token = created.get("$.accessToken");
    assertThat((Integer) created.get("$.companiesNotified")).isGreaterThanOrEqualTo(2);
    assertThat(post("/api/v1/public/travel-requests", customer, m("categoryId", categoryId("VISA"), "destinationText", "Almaniya", "adults", 1, "contactName", "X", "contactPhone", "0501112233", "consentShare", false)).status()).isEqualTo(422);

    // Companies see the requirement but never the requester's identity.
    var list = get("/api/v1/business/requests?state=open", a.token());
    assertThat((Integer) list.get("$.totalElements")).isGreaterThanOrEqualTo(1);
    String requestId = list.<List<Map<String, Object>>>get("$.items").stream().filter(i -> created.get("$.code").equals(i.get("code"))).findFirst().orElseThrow().get("id").toString();
    var view = get("/api/v1/business/requests/" + requestId, a.token());
    assertThat(view.status()).isEqualTo(200);
    assertThat(view.body()).doesNotContain("Leyla").doesNotContain("0557778899").doesNotContain("leyla@example.com");
    assertThat((Boolean) view.get("$.contactShared")).isFalse();

    var offerA = put("/api/v1/business/requests/" + requestId + "/offer", a.token(), m("title", "İstanbul 5 gecə, 4* otel", "price", 1200, "currency", "USD", "hotelName", "Sultan Palace", "nights", 5, "inclusions", "Uçuş, otel, transfer"));
    assertThat(offerA.status()).isEqualTo(200);
    var absurd = put("/api/v1/business/requests/" + requestId + "/offer", b.token(), m("title", "Səhv rəqəm", "price", 10000000000L, "currency", "USD"));
    assertThat(absurd.status()).as(absurd.body()).isEqualTo(422);
    var offerB = put("/api/v1/business/requests/" + requestId + "/offer", b.token(), m("title", "İstanbul ekonom", "price", 1050, "currency", "USD", "hotelName", "City Inn", "nights", 5));
    assertThat(offerB.status()).isEqualTo(200);
    assertThat(put("/api/v1/business/requests/" + requestId + "/offer", b.token(), m("title", "İstanbul ekonom", "price", 1000, "currency", "USD", "nights", 5)).status()).isEqualTo(200); // update, not a second offer

    var requester = get("/api/v1/public/travel-requests/" + token, customer);
    assertThat(requester.status()).isEqualTo(200);
    assertThat((String) requester.get("$.request.status")).isEqualTo("OFFERS_RECEIVED");
    List<Map<String, Object>> offers = requester.get("$.offers");
    assertThat(offers).hasSize(2);
    assertThat(offers.get(0).get("price").toString()).startsWith("1000"); // cheapest first
    String chosen = (String) offers.stream().filter(o -> "Sultan Palace".equals(o.get("hotelName"))).findFirst().orElseThrow().get("id");

    var selected = post("/api/v1/public/travel-requests/" + token + "/offers/" + chosen + "/select", customer, null);
    assertThat(selected.status()).isEqualTo(200);
    String code = selected.get("$.bookingCode");

    // Only the chosen company now has the booking and the contact; the other one was told the request moved on.
    var bookings = get("/api/v1/business/bookings?q=" + code, a.token());
    assertThat((Integer) bookings.get("$.totalElements")).isEqualTo(1);
    assertThat((String) bookings.get("$.items[0].source")).isEqualTo("TRAVEL_REQUEST");
    assertThat((Integer) get("/api/v1/business/bookings", b.token()).get("$.totalElements")).isEqualTo(0);
    var shared = get("/api/v1/business/requests/" + requestId, a.token());
    assertThat((Boolean) shared.get("$.contactShared")).isTrue();
    assertThat((String) shared.get("$.contactName")).isEqualTo("Leyla Həsənova");
    assertThat(get("/api/v1/business/requests/" + requestId, b.token()).<Boolean>get("$.contactShared")).isFalse();
    assertThat(post("/api/v1/public/travel-requests/" + token + "/offers/" + chosen + "/select", customer, null).status()).isEqualTo(409);
    // marketplace sourced booking carries a commission snapshot
    var comm = jdbc.sql("SELECT percent FROM commission_records cr JOIN bookings bk ON bk.id = cr.booking_id WHERE bk.code = :c").param("c", code).query(java.math.BigDecimal.class).single();
    assertThat(comm).isEqualByComparingTo("15");
  }

  @Test
  void quotationLifecycleFromDraftToBookingWithoutCommission() {
    Company c = approvedCompany("Xəzər Səyahət", "3333333333");
    var customer = post("/api/v1/business/customers", c.token(), m("fullName", "Rauf Əliyev", "phone", "0701234567", "email", "rauf@example.com", "source", "PHONE"));
    assertThat(customer.status()).isEqualTo(201);
    String customerId = customer.get("$.id");
    var lead = post("/api/v1/business/leads", c.token(), m("title", "Dubay ailə tətili", "contactName", "Rauf Əliyev", "contactPhone", "0701234567", "customerId", customerId, "source", "WHATSAPP", "amount", 3000, "currency", "USD"));
    assertThat(lead.status()).isEqualTo(201);
    String leadId = lead.get("$.card.id");

    var q = post("/api/v1/business/quotations", c.token(), m("title", "Dubay 6 gün", "customerId", customerId, "leadId", leadId, "currency", "USD", "options", List.of(
        m("title", "Standart", "travelers", 4, "items", List.of(m("description", "Uçuş", "quantity", 4, "unitPrice", 300), m("description", "Otel 5 gecə", "quantity", 1, "unitPrice", 900))),
        m("title", "Premium", "recommended", true, "travelers", 4, "items", List.of(m("description", "Uçuş biznes", "quantity", 4, "unitPrice", 600), m("description", "Otel 5 gecə", "quantity", 1, "unitPrice", 1500))))));
    assertThat(q.status()).isEqualTo(201);
    String id = q.get("$.id");
    assertThat(new java.math.BigDecimal(q.get("$.options[0].total").toString())).isEqualByComparingTo("2100");
    assertThat(post("/api/v1/business/quotations/" + id + "/convert", c.token(), null).status()).isEqualTo(409); // not accepted yet

    var sent = post("/api/v1/business/quotations/" + id + "/send", c.token(), null);
    assertThat(sent.status()).isEqualTo(200);
    String url = sent.get("$.shareUrl");
    String token = url.substring(url.lastIndexOf('/') + 1);
    assertThat(put("/api/v1/business/quotations/" + id, c.token(), m("title", "x", "currency", "USD", "options", List.of(m("title", "a", "items", List.of(m("description", "b", "quantity", 1, "unitPrice", 1)))))).status()).isEqualTo(409);

    var viewed = get("/api/v1/public/offers/" + token, null);
    assertThat(viewed.status()).isEqualTo(200);
    assertThat((String) viewed.get("$.status")).isEqualTo("VIEWED");
    assertThat(get("/api/v1/public/offers/not-a-real-token", null).status()).isEqualTo(404);
    String premium = viewed.<List<Map<String, Object>>>get("$.options").stream().filter(o -> "Premium".equals(o.get("title"))).findFirst().orElseThrow().get("id").toString();
    assertThat(post("/api/v1/public/offers/" + token + "/accept", null, m("note", "Premium olsun")).status()).isEqualTo(422);
    var accepted = post("/api/v1/public/offers/" + token + "/accept", null, m("optionId", premium, "note", "Premium olsun"));
    assertThat(accepted.status()).isEqualTo(200);
    assertThat((String) accepted.get("$.status")).isEqualTo("ACCEPTED");
    assertThat(post("/api/v1/public/offers/" + token + "/reject", null, m("note", "x")).status()).isEqualTo(409); // already decided
    assertThat(get("/api/v1/business/bookings", c.token()).<Integer>get("$.totalElements")).isEqualTo(0); // acceptance is not a booking

    var booking = post("/api/v1/business/quotations/" + id + "/convert", c.token(), m("initialStatus", "CONFIRMED"));
    assertThat(booking.status()).isEqualTo(200);
    assertThat((String) booking.get("$.source")).isEqualTo("QUOTATION");
    assertThat(new java.math.BigDecimal(booking.get("$.total").toString())).isEqualByComparingTo("3900");
    assertThat(jdbc.sql("SELECT count(*) FROM commission_records WHERE booking_id = :b").param("b", UUID.fromString(booking.get("$.id"))).query(Long.class).single()).isEqualTo(0L); // own channel: no commission
    assertThat(get("/api/v1/business/leads/" + leadId, c.token()).<String>get("$.card.status")).isEqualTo("WON");
    assertThat(get("/api/v1/business/quotations/" + id, c.token()).<String>get("$.status")).isEqualTo("CONVERTED");
  }
}
