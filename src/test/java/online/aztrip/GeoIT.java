package online.aztrip;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.jayway.jsonpath.JsonPath;
import java.util.List;
import online.aztrip.geo.GeoNamesClient;
import online.aztrip.support.BaseIT;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

class GeoIT extends BaseIT {
  @MockitoBean GeoNamesClient source;

  @Test
  void listsCountriesAndCitiesInAzerbaijani() throws Exception {
    when(source.countryCodes()).thenReturn("{\"results\":[{\"country_code\":\"TR\"},{\"country_code\":\"AZ\"},{\"country_code\":\"EG\"},{\"country_code\":null}]}");
    when(source.cities("AZ")).thenReturn("[{\"name\":\"Baku\"},{\"name\":\"Ganja\"},{\"name\":\"Gobustan\"},{\"name\":\"Qobustan\"}]");
    when(source.cities("TR")).thenThrow(new IllegalStateException("down"));

    var countries = get("/api/v1/public/geo/countries", null);
    assertThat(countries.status()).isEqualTo(200);
    assertThat(JsonPath.<List<String>>read(countries.body(), "$[*].name")).containsExactly("Azərbaycan", "Misir", "Türkiyə");

    var cities = get("/api/v1/public/geo/cities?country=AZ", null);
    assertThat(JsonPath.<List<String>>read(cities.body(), "$")).containsExactly("Bakı", "Gəncə", "Qobustan");
    get("/api/v1/public/geo/cities?country=AZ", null);
    verify(source, times(1)).cities("AZ");

    assertThat(get("/api/v1/public/geo/cities?country=ZZ", null).status()).isEqualTo(404);
    assertThat(get("/api/v1/public/geo/cities?country=TR", null).status()).isEqualTo(503);
  }
}
