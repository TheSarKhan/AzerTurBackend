package online.aztrip.identity;

import online.aztrip.common.ApiException;
import online.aztrip.common.AppProperties;
import java.util.List;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.stereotype.Component;

/** Checks the ID token the "Sign in with Google" button hands to the browser: Google's signature, our client id, not expired. */
@Component
public class GoogleTokenVerifier {
  private static final String CERTS = "https://www.googleapis.com/oauth2/v3/certs";
  private static final List<String> ISSUERS = List.of("https://accounts.google.com", "accounts.google.com");

  /** {@code authoritative}: Google itself runs the mailbox, so it can vouch for who owns the address today. */
  public record GoogleIdentity(String subject, String email, boolean authoritative, String name, String picture) {}

  private final String clientId;
  private final JwtDecoder decoder;

  public GoogleTokenVerifier(AppProperties props) {
    this.clientId = props.getGoogle().getClientId().trim();
    NimbusJwtDecoder d = NimbusJwtDecoder.withJwkSetUri(CERTS).build(); // keys are fetched on first use and cached
    d.setJwtValidator(validator(clientId));
    this.decoder = d;
  }

  /** Empty while Google sign-in is not configured; the site then does not show the button. */
  public String clientId() {
    return clientId;
  }

  public GoogleIdentity verify(String credential) {
    if (clientId.isEmpty()) throw ApiException.badRequest("GOOGLE_NOT_CONFIGURED", "Google ilə giriş hələ qoşulmayıb");
    try {
      return identity(decoder.decode(credential));
    } catch (JwtException e) {
      throw ApiException.unauthorized("GOOGLE_TOKEN_INVALID", "Google girişi təsdiqlənmədi, yenidən cəhd edin");
    }
  }

  static OAuth2TokenValidator<Jwt> validator(String clientId) {
    return new DelegatingOAuth2TokenValidator<>(
        new JwtTimestampValidator(),
        new JwtClaimValidator<Object>("exp", exp -> exp != null),
        new JwtClaimValidator<Object>("iss", iss -> iss != null && ISSUERS.contains(iss.toString())),
        new JwtClaimValidator<List<String>>("aud", aud -> aud != null && aud.contains(clientId)),
        new JwtClaimValidator<Object>("email_verified", v -> v != null && "true".equals(v.toString())),
        new JwtClaimValidator<Object>("email", v -> v != null && !v.toString().isBlank()),
        new JwtClaimValidator<Object>("sub", v -> v != null && !v.toString().isBlank()));
  }

  static GoogleIdentity identity(Jwt jwt) {
    String email = jwt.getClaimAsString("email");
    boolean authoritative = email.toLowerCase().endsWith("@gmail.com") || jwt.hasClaim("hd");
    return new GoogleIdentity(jwt.getSubject(), email, authoritative, jwt.getClaimAsString("name"), jwt.getClaimAsString("picture"));
  }
}
