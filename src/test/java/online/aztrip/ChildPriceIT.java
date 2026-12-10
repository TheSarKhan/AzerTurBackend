package online.aztrip;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import online.aztrip.support.MarketIT;
import org.junit.jupiter.api.Test;

/** A child or infant with no listed amount pays the tour's share of the chosen room's adult price. */
class ChildPriceIT extends MarketIT {

  @Test
  void childAndInfantPriceFollowsTheChosenRoom() {
    Company c = approvedCompany("Uşaq Tur", "1234500123");
    String base = "/api/v1/business/tours/" + publishedTour(c, "Ailəvi Quba turu", 6, "quba");
    var editor = get(base, c.token());
    String slug = editor.get("$.slug");
    String standard = editor.get("$.rooms[0].id");
    String lux = editor.get("$.rooms[1].id");
    String listed = editor.get("$.departures[0].id");
    assertThat(post(base + "/departures", c.token(), m("departureDate", LocalDate.now().plusDays(60).toString(), "returnDate", LocalDate.now().plusDays(61).toString(), "capacity", 6,
        "prices", List.of(m("passengerType", "ADULT", "amount", 200), m("roomOptionId", lux, "passengerType", "ADULT", "amount", 260)))).status()).isEqualTo(201);
    List<Map<String, Object>> departures = get(base, c.token()).get("$.departures");
    String adultOnly = departures.stream().map(d -> (String) d.get("id")).filter(d -> !d.equals(listed)).findFirst().orElseThrow();

    // nothing set: a child pays the full price, an infant travels free
    assertUnitPrices(slug, adultOnly, lux, 260, 260, 0);

    Map<String, Object> changed = new LinkedHashMap<>(get(base, c.token()).<Map<String, Object>>get("$.base"));
    changed.put("childPercent", 70);
    changed.put("infantPercent", 10);
    assertThat(put(base, c.token(), changed).status()).isEqualTo(200);
    assertThat(get(base, c.token()).<Integer>get("$.base.childPercent")).isEqualTo(70);

    assertUnitPrices(slug, adultOnly, lux, 260, 182, 26);
    assertUnitPrices(slug, adultOnly, standard, 200, 140, 20);
    // an amount the company listed for the date still wins over the percentage
    assertUnitPrices(slug, listed, standard, 200, 120, 0);
  }

  private void assertUnitPrices(String slug, String departure, String room, double adult, double child, double infant) {
    var quote = post("/api/v1/public/tours/" + slug + "/quote", null, m("departureId", departure, "roomOptionId", room, "adults", 1, "children", 1, "infants", 1));
    assertThat(quote.status()).isEqualTo(200);
    List<Number> prices = quote.get("$.lines[*].unitPrice");
    assertThat(prices).extracting(Number::doubleValue).containsExactly(adult, child, infant);
  }
}
