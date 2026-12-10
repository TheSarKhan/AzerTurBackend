package online.aztrip;

import static org.assertj.core.api.Assertions.assertThat;

import online.aztrip.support.BaseIT;
import org.junit.jupiter.api.Test;

class AuthIT extends BaseIT {

  @Test
  void customerRegistersLogsInRefreshesAndReuseIsDetected() {
    var reg = post("/api/v1/auth/register", null, m("email", "ali@example.com", "password", "Secret123", "fullName", "Əli Məmmədov", "phone", "050 123 45 67"));
    assertThat(reg.status()).isEqualTo(201);
    String access = reg.get("$.accessToken");
    String refresh = reg.get("$.refreshToken");
    assertThat((String) reg.get("$.me.user.email")).isEqualTo("ali@example.com");

    var me = get("/api/v1/auth/me", access);
    assertThat(me.status()).isEqualTo(200);
    assertThat((String) me.get("$.user.fullName")).isEqualTo("Əli Məmmədov");

    assertThat(get("/api/v1/auth/me", null).status()).isEqualTo(401);
    assertThat(get("/api/v1/business/auth/me", access).status()).isEqualTo(403);

    var bad = post("/api/v1/auth/login", null, m("email", "ali@example.com", "password", "wrong-pass1"));
    assertThat(bad.status()).isEqualTo(401);
    assertThat((String) bad.get("$.code")).isEqualTo("INVALID_CREDENTIALS");

    var dup = post("/api/v1/auth/register", null, m("email", "ALI@example.com", "password", "Secret123", "fullName", "X"));
    assertThat(dup.status()).isEqualTo(409);

    var weak = post("/api/v1/auth/register", null, m("email", "weak@example.com", "password", "abcdefgh", "fullName", "X"));
    assertThat(weak.status()).isEqualTo(422);

    var refreshed = post("/api/v1/auth/refresh", null, m("refreshToken", refresh));
    assertThat(refreshed.status()).isEqualTo(200);
    String refresh2 = refreshed.get("$.refreshToken");

    // Presenting the rotated token again kills the whole session family.
    assertThat(post("/api/v1/auth/refresh", null, m("refreshToken", refresh)).status()).isEqualTo(401);
    assertThat(post("/api/v1/auth/refresh", null, m("refreshToken", refresh2)).status()).isEqualTo(401);
  }

  @Test
  void passwordResetFlowWorks() {
    post("/api/v1/auth/register", null, m("email", "reset@example.com", "password", "Secret123", "fullName", "Reset User"));
    assertThat(post("/api/v1/auth/forgot-password", null, m("email", "reset@example.com")).status()).isEqualTo(202);
    assertThat(post("/api/v1/auth/forgot-password", null, m("email", "nobody@example.com")).status()).isEqualTo(202);
    var queued = jdbc.sql("SELECT count(*) FROM email_outbox WHERE to_email = 'reset@example.com' AND subject LIKE '%bərpası%'").query(Long.class).single();
    assertThat(queued).isEqualTo(1L);
  }

  @Test
  void signUpNeedsOnlyEmailAndPassword() {
    var before = post("/api/v1/auth/check-email", null, m("email", "quick@example.com"));
    assertThat(before.status()).isEqualTo(200);
    assertThat((Boolean) before.get("$.exists")).isFalse();

    var reg = post("/api/v1/auth/register", null, m("email", "quick@example.com", "password", "Secret123"));
    assertThat(reg.status()).isEqualTo(201);
    assertThat((String) reg.get("$.me.user.fullName")).isEmpty();

    var after = post("/api/v1/auth/check-email", null, m("email", "QUICK@example.com"));
    assertThat((Boolean) after.get("$.exists")).isTrue();
    assertThat(post("/api/v1/auth/check-email", null, m("email", "not-an-email")).status()).isEqualTo(422);
  }
}
