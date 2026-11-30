package online.aztrip.security;

import com.nimbusds.jose.jwk.source.ImmutableSecret;
import java.time.Instant;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;
import javax.crypto.spec.SecretKeySpec;
import lombok.extern.slf4j.Slf4j;
import online.aztrip.common.AppProperties;
import online.aztrip.identity.UserType;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.stereotype.Component;

/** Issues and verifies short-lived HS256 access tokens. */
@Slf4j
@Component
public class JwtService {
  private static final String ISSUER = "aztrip";
  private final JwtEncoder encoder;
  private final JwtDecoder decoder;
  private final long accessMinutes;

  public JwtService(AppProperties props) {
    String configured = props.getSecurity().getJwtSecret();
    byte[] key;
    if (configured == null || configured.isBlank()) {
      log.warn("JWT_SECRET is not configured; using an ephemeral key. Tokens will not survive a restart.");
      key = new byte[48];
      new java.security.SecureRandom().nextBytes(key);
    } else {
      key = Base64.getDecoder().decode(configured);
      if (key.length < 32) throw new IllegalStateException("JWT_SECRET must be at least 32 bytes, base64 encoded");
    }
    SecretKeySpec secret = new SecretKeySpec(key, "HmacSHA256");
    this.encoder = new NimbusJwtEncoder(new ImmutableSecret<>(secret));
    this.decoder = NimbusJwtDecoder.withSecretKey(secret).macAlgorithm(MacAlgorithm.HS256).build();
    this.accessMinutes = props.getSecurity().getAccessTokenMinutes();
  }

  public record Issued(String token, Instant expiresAt) {}

  public Issued issue(UUID userId, UserType type, UUID companyId, UUID memberId, UUID sessionId) {
    Instant now = Instant.now();
    Instant exp = now.plusSeconds(accessMinutes * 60);
    JwtClaimsSet.Builder b =
        JwtClaimsSet.builder()
            .issuer(ISSUER)
            .subject(userId.toString())
            .issuedAt(now)
            .expiresAt(exp)
            .claim("typ", type.name())
            .claim("sid", sessionId.toString());
    if (companyId != null) b.claim("cid", companyId.toString());
    if (memberId != null) b.claim("mid", memberId.toString());
    String token =
        encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), b.build())).getTokenValue();
    return new Issued(token, exp);
  }

  public Optional<Jwt> parse(String token) {
    try {
      Jwt jwt = decoder.decode(token);
      return ISSUER.equals(jwt.getClaimAsString("iss")) ? Optional.of(jwt) : Optional.empty();
    } catch (Exception e) {
      return Optional.empty();
    }
  }
}
