package online.aztrip.geo;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.text.Collator;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import online.aztrip.common.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/** Countries and cities for dropdowns. Answers are kept for a day, and an old answer beats an error. */
@Slf4j
@Service
public class GeoService {
  private static final Duration KEEP = Duration.ofHours(24);
  private static final Locale AZ = Locale.of("az");

  public record Country(String code, String name) {}

  private record Codes(List<Code> results) {}

  private record Code(@JsonProperty("country_code") String code) {}

  private record City(String name) {}

  private record Cached(Object value, Instant until) {}

  private final GeoNamesClient source;
  private final JsonMapper json;
  private final Map<String, Cached> cache = new ConcurrentHashMap<>();

  public GeoService(GeoNamesClient source, JsonMapper json) {
    this.source = source;
    this.json = json;
  }

  /** Azerbaijan first, the rest in Azerbaijani alphabetical order. */
  public List<Country> countries() {
    return cached("countries", () -> {
      Collator order = Collator.getInstance(AZ);
      return json.readValue(source.countryCodes(), Codes.class).results().stream()
          .map(Code::code)
          .filter(code -> code != null && code.matches("[A-Z]{2}"))
          .map(code -> new Country(code, Locale.of("", code).getDisplayCountry(AZ)))
          .filter(c -> !c.name().equals(c.code()))
          .sorted(Comparator.<Country, Boolean>comparing(c -> !c.code().equals("AZ")).thenComparing(Country::name, order))
          .toList();
    });
  }

  /** The cities of one country, biggest first. */
  public List<String> cities(String code) {
    if (countries().stream().noneMatch(c -> c.code().equals(code))) throw ApiException.notFound("COUNTRY_NOT_FOUND", "Ölkə tapılmadı");
    return cached("cities:" + code, () -> Arrays.stream(json.readValue(source.cities(code), City[].class))
        .map(City::name)
        .filter(name -> name != null && !name.isBlank())
        .map(name -> "AZ".equals(code) ? AzerbaijaniCityNames.of(name) : name)
        .distinct()
        .toList());
  }

  @SuppressWarnings("unchecked")
  private <T> T cached(String key, Supplier<T> load) {
    Cached hit = cache.get(key);
    if (hit != null && hit.until().isAfter(Instant.now())) return (T) hit.value();
    try {
      T value = load.get();
      cache.put(key, new Cached(value, Instant.now().plus(KEEP)));
      return value;
    } catch (RuntimeException e) {
      log.warn("Could not load {}: {}", key, e.toString());
      if (hit != null) return (T) hit.value();
      throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "GEO_UNAVAILABLE", "Siyahı hazırda yüklənmir. Bir azdan yenidən cəhd et");
    }
  }
}
