package online.aztrip.hotel;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.springframework.stereotype.Component;

/**
 * OpenStreetMap's free place search (Nominatim). Its usage policy allows one request per second and no
 * search-as-you-type, so calls are spaced out here and the panel only asks when a button is pressed.
 */
@Component
public class PlaceSearchClient {
  private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).build();
  private long lastCall;

  /** {@code [{"name":"…","display_name":"…","lat":"36.8","lon":"30.6"}, …]} */
  public synchronized String search(String query, String countryCode) {
    String url = "https://nominatim.openstreetmap.org/search?format=jsonv2&limit=5&accept-language=az,en&q=" + URLEncoder.encode(query, StandardCharsets.UTF_8)
        + (countryCode == null ? "" : "&countrycodes=" + URLEncoder.encode(countryCode.toLowerCase(), StandardCharsets.UTF_8));
    try {
      long wait = lastCall + 1100 - System.currentTimeMillis();
      if (wait > 0) Thread.sleep(wait);
      lastCall = System.currentTimeMillis();
      var request = HttpRequest.newBuilder(URI.create(url)).header("User-Agent", "hotel-directory/1.0").timeout(Duration.ofSeconds(10)).build();
      var response = http.send(request, HttpResponse.BodyHandlers.ofString());
      if (response.statusCode() != 200) throw new IllegalStateException("Place search answered " + response.statusCode());
      return response.body();
    } catch (IOException e) {
      throw new IllegalStateException("Place search is not reachable", e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Interrupted while searching for a place", e);
    }
  }
}
