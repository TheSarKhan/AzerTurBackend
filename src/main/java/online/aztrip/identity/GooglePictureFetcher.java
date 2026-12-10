package online.aztrip.identity;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/** Downloads the profile picture of a Google account. Only Google's own image servers are ever contacted. */
@Slf4j
@Component
public class GooglePictureFetcher {
  private static final int MAX_BYTES = 5 * 1024 * 1024;
  private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).followRedirects(HttpClient.Redirect.NEVER).build();

  /** Empty when there is no usable picture; a missing photo must never stop a sign-in. */
  public Optional<byte[]> fetch(String url) {
    Optional<URI> picture = allowed(url);
    if (picture.isEmpty()) return Optional.empty();
    try {
      HttpResponse<InputStream> response = http.send(HttpRequest.newBuilder(picture.get()).timeout(Duration.ofSeconds(5)).build(), HttpResponse.BodyHandlers.ofInputStream());
      try (InputStream body = response.body()) {
        if (response.statusCode() != 200) return Optional.empty();
        byte[] data = body.readNBytes(MAX_BYTES + 1);
        return data.length > MAX_BYTES ? Optional.empty() : Optional.of(data);
      }
    } catch (IOException e) {
      log.warn("Google profile picture could not be downloaded: {}", e.toString());
      return Optional.empty();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return Optional.empty();
    }
  }

  static Optional<URI> allowed(String url) {
    if (url == null) return Optional.empty();
    try {
      // the address ends in "=s96-c" (96 px); ask for a sharper one
      URI u = URI.create(url.replaceFirst("=s\\d+-c$", "=s512-c"));
      boolean google = "https".equals(u.getScheme()) && u.getHost() != null && u.getHost().endsWith(".googleusercontent.com") && u.getUserInfo() == null && u.getPort() == -1;
      return google ? Optional.of(u) : Optional.empty();
    } catch (IllegalArgumentException e) {
      return Optional.empty();
    }
  }
}
