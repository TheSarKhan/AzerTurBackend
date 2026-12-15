package online.aztrip;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import online.aztrip.support.MarketIT;
import org.junit.jupiter.api.Test;

class TourPriceModeIT extends MarketIT {
  @Test
  void priceModeCannotChangeWhileDeparturesHavePrices() {
    Company company = approvedCompany("Qiymət Rejimi Tur", "5555555599");
    var created = post("/api/v1/business/tours", company.token(), m("title", "Qiymət testi", "categoryId", categoryId("DOMESTIC_TOUR"), "currency", "AZN", "priceMode", "PER_PERSON"));
    assertThat(created.status()).isEqualTo(201);
    String base = "/api/v1/business/tours/" + created.get("$.id");
    var date = post(base + "/departures", company.token(), m("departureDate", LocalDate.now().plusDays(30).toString(), "capacity", 5,
        "prices", List.of(m("passengerType", "ADULT", "amount", 100))));
    assertThat(date.status()).isEqualTo(201);
    Map<String, Object> update = new java.util.LinkedHashMap<>(date.<Map<String, Object>>get("$.base"));
    update.put("priceMode", "PER_PACKAGE");
    var rejected = put(base, company.token(), update);
    assertThat(rejected.status()).isEqualTo(409);
    assertThat((String) rejected.get("$.code")).isEqualTo("PRICE_MODE_LOCKED");
    assertThat((String) get(base, company.token()).get("$.base.priceMode")).isEqualTo("PER_PERSON");
  }
}
