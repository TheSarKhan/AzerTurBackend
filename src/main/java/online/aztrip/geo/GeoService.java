package online.aztrip.geo;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.text.Collator;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import online.aztrip.common.ApiException;
import org.springframework.stereotype.Service;

/**
 * Countries and cities for dropdowns, from the GeoNames list shipped with the application (see geo/NOTICE), so that no
 * outside service has to answer while somebody is filling in a form.
 */
@Service
public class GeoService {
  private static final Locale AZ = Locale.of("az");

  public record Country(String code, String name) {}

  private final Map<String, List<String>> cities = load();
  private final List<Country> countries = named(cities);

  /** Azerbaijan first, the rest in Azerbaijani alphabetical order. */
  public List<Country> countries() {
    return countries;
  }

  /** The cities of one country, biggest first. */
  public List<String> cities(String code) {
    List<String> found = cities.get(code);
    if (found == null) throw ApiException.notFound("COUNTRY_NOT_FOUND", "Ölkə tapılmadı");
    return found;
  }

  private static List<Country> named(Map<String, List<String>> cities) {
    Collator order = Collator.getInstance(AZ);
    return cities.keySet().stream()
        .map(code -> new Country(code, Locale.of("", code).getDisplayCountry(AZ)))
        .filter(c -> !c.name().equals(c.code()))
        .sorted(Comparator.<Country, Boolean>comparing(c -> !c.code().equals("AZ")).thenComparing(Country::name, order))
        .toList();
  }

  private static Map<String, List<String>> load() {
    Map<String, List<String>> byCountry = new HashMap<>();
    try (var in = new BufferedReader(new InputStreamReader(new GZIPInputStream(GeoService.class.getResourceAsStream("/geo/cities.tsv.gz")), StandardCharsets.UTF_8))) {
      for (String line = in.readLine(); line != null; line = in.readLine()) {
        String code = line.substring(0, 2);
        String name = line.substring(3);
        byCountry.computeIfAbsent(code, c -> new ArrayList<>()).add("AZ".equals(code) ? AzerbaijaniCityNames.of(name) : name);
      }
    } catch (IOException e) {
      throw new UncheckedIOException("The city list cannot be read", e);
    }
    byCountry.replaceAll((code, names) -> names.stream().distinct().toList());
    return byCountry;
  }
}
