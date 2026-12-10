package online.aztrip.identity;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import org.junit.jupiter.api.Test;

class GooglePictureFetcherTest {
  @Test
  void onlyGoogleImageServersAreContacted() {
    assertThat(GooglePictureFetcher.allowed("https://lh3.googleusercontent.com/a/abc=s96-c"))
        .contains(URI.create("https://lh3.googleusercontent.com/a/abc=s512-c"));
    for (String bad : new String[] {null, "http://lh3.googleusercontent.com/a", "https://evil.example/a", "https://googleusercontent.com.evil.example/a",
        "https://lh3.googleusercontent.com@evil.example/a", "https://lh3.googleusercontent.com:8443/a", "file:///etc/passwd", "not a url"})
      assertThat(GooglePictureFetcher.allowed(bad)).as(String.valueOf(bad)).isEmpty();
  }
}
