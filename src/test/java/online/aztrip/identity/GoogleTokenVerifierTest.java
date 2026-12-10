package online.aztrip.identity;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;

class GoogleTokenVerifierTest {
  private static Jwt token(Consumer<Jwt.Builder> change) {
    Jwt.Builder b = Jwt.withTokenValue("t").header("alg", "RS256")
        .issuer("https://accounts.google.com").audience(List.of("our-client")).subject("108")
        .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(600))
        .claim("email", "ali@gmail.com").claim("email_verified", true).claim("name", "Əli");
    change.accept(b);
    return b.build();
  }

  private static boolean accepted(Consumer<Jwt.Builder> change) {
    return !GoogleTokenVerifier.validator("our-client").validate(token(change)).hasErrors();
  }

  @Test
  void acceptsOnlyTokensIssuedByGoogleForOurSite() {
    assertThat(accepted(b -> {})).isTrue();
    assertThat(accepted(b -> b.audience(List.of("someone-else")))).isFalse();
    assertThat(accepted(b -> b.issuer("https://evil.example"))).isFalse();
    assertThat(accepted(b -> b.issuedAt(Instant.now().minusSeconds(7200)).expiresAt(Instant.now().minusSeconds(3600)))).isFalse();
    assertThat(accepted(b -> b.claim("email_verified", false))).isFalse();
  }

  @Test
  void onlyGmailAndWorkspaceAddressesCanTakeOverAnExistingAccount() {
    assertThat(GoogleTokenVerifier.identity(token(b -> {})).authoritative()).isTrue();
    assertThat(GoogleTokenVerifier.identity(token(b -> b.claim("email", "ali@mail.ru"))).authoritative()).isFalse();
    assertThat(GoogleTokenVerifier.identity(token(b -> b.claim("email", "ali@firma.az").claim("hd", "firma.az"))).authoritative()).isTrue();
  }
}
