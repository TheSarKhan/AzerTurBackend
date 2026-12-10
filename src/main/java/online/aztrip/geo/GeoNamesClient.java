package online.aztrip.geo;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.springframework.stereotype.Component;

/** The GeoNames list of cities with at least 1000 people, served without a key by Opendatasoft. */
@Component
public class GeoNamesClient {
  private static final String DATASET = "https://public.opendatasoft.com/api/explore/v2.1/catalog/datasets/geonames-all-cities-with-a-population-1000";
  private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).build();

  /** {@code {"results":[{"country_code":"AZ"}, …]}} */
  public String countryCodes() {
    return get("/records?select=country_code&group_by=country_code&limit=300");
  }

  /** {@code [{"name":"Baku"}, …]}, biggest city first. The code must already be known to be a country code. */
  public String cities(String code) {
    return get("/exports/json?select=name&order_by=population%20desc&where=" + URLEncoder.encode("country_code=\"" + code + "\"", StandardCharsets.UTF_8));
  }

  private String get(String path) {
    try {
      var response = http.send(HttpRequest.newBuilder(URI.create(DATASET + path)).timeout(Duration.ofSeconds(10)).build(), HttpResponse.BodyHandlers.ofString());
      if (response.statusCode() != 200) throw new IllegalStateException("GeoNames answered " + response.statusCode());
      return response.body();
    } catch (IOException e) {
      throw new IllegalStateException("GeoNames is not reachable", e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Interrupted while asking GeoNames", e);
    }
  }
}
