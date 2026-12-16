package online.aztrip;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import java.util.List;
import online.aztrip.support.BaseIT;
import org.junit.jupiter.api.Test;

class GeoIT extends BaseIT {
  @Test
  void listsCountriesAndCitiesInAzerbaijani() throws Exception {
    var countries = get("/api/v1/public/geo/countries", null);
    assertThat(countries.status()).isEqualTo(200);
    List<String> names = JsonPath.read(countries.body(), "$[*].name");
    assertThat(names).hasSizeGreaterThan(200).startsWith("Azərbaycan").contains("Misir", "Türkiyə");

    var cities = get("/api/v1/public/geo/cities?country=AZ", null);
    assertThat(cities.status()).isEqualTo(200);
    assertThat(JsonPath.<List<String>>read(cities.body(), "$")).startsWith("Bakı").contains("Gəncə", "Sumqayıt", "Şəki").doesNotHaveDuplicates();

    assertThat(JsonPath.<List<String>>read(get("/api/v1/public/geo/cities?country=TR", null).body(), "$")).startsWith("Istanbul", "Ankara");
    assertThat(get("/api/v1/public/geo/cities?country=ZZ", null).status()).isEqualTo(404);
  }
}
