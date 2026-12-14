package online.aztrip;

import static org.assertj.core.api.Assertions.assertThat;

import online.aztrip.support.BaseIT;
import org.junit.jupiter.api.Test;

class AuthIT extends BaseIT {

  @Test
  void customerRegistersLogsInRefreshesAndReuseIsDetected() {
    var reg = post("/api/v1/auth/register", null, m("email", "ali@example.com", "password", "Secret123", "fullName", "Əli Məmmədov", "phone", "050 123 45 67"));
    assertThat(reg.status()).isEqualTo(202);
    assertThat(reg.body()).doesNotContain("accessToken");
    confirmEmail("ali@example.com");

    var in = post("/api/v1/auth/login", null, m("email", "ali@example.com", "password", "Secret123"));
    assertThat(in.status()).isEqualTo(200);
    String access = in.get("$.accessToken");
    String refresh = in.get("$.refreshToken");
    assertThat((String) in.get("$.me.user.email")).isEqualTo("ali@example.com");

    var me = get("/api/v1/auth/me", access);
    assertThat(me.status()).isEqualTo(200);
    assertThat((String) me.get("$.user.fullName")).isEqualTo("Əli Məmmədov");

    assertThat(get("/api/v1/auth/me", null).status()).isEqualTo(401);
    assertThat(get("/api/v1/business/auth/me", access).status()).isEqualTo(403);

    var bad = post("/api/v1/auth/login", null, m("email", "ali@example.com", "password", "wrong-pass1"));
    assertThat(bad.status()).isEqualTo(401);
    assertThat((String) bad.get("$.code")).isEqualTo("INVALID_CREDENTIALS");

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
    assertThat(mails("reset@example.com", "bərpası")).isEqualTo(1L);
  }

  @Test
  void passwordResetReachesTheOwnerFromAnyWindow() {
    registerCustomer("anywindow@example.com", "Secret123", "");
    for (String window : new String[] {"/api/v1/auth", "/api/v1/business/auth", "/api/v1/admin/auth"})
      assertThat(post(window + "/forgot-password", null, m("email", "anywindow@example.com")).status()).isEqualTo(202);
    assertThat(mails("anywindow@example.com", "bərpası")).isEqualTo(3L);
  }

  @Test
  void signUpAnswersTheSameWhetherOrNotTheAddressIsTaken() {
    var first = post("/api/v1/auth/register", null, m("email", "quick@example.com", "password", "Secret123"));
    registerCustomer("taken@example.com", "Secret123", "");
    var taken = post("/api/v1/auth/register", null, m("email", "TAKEN@example.com", "password", "Other1234"));

    assertThat(first.status()).isEqualTo(202);
    assertThat(taken.status()).isEqualTo(first.status());
    assertThat(taken.body()).isEqualTo(first.body());
    // only the owner of the address is told, and the password stays as it was
    assertThat(mails("taken@example.com", "artıq var")).isEqualTo(1L);
    assertThat(post("/api/v1/auth/login", null, m("email", "taken@example.com", "password", "Other1234")).status()).isEqualTo(401);
    assertThat(post("/api/v1/auth/login", null, m("email", "taken@example.com", "password", "Secret123")).status()).isEqualTo(200);
  }

  @Test
  void anAccountOpensOnlyAfterTheAddressIsConfirmed() {
    post("/api/v1/auth/register", null, m("email", "waiting@example.com", "password", "Secret123"));

    // the right password answers exactly like a wrong one and like an address nobody has
    var waiting = post("/api/v1/auth/login", null, m("email", "waiting@example.com", "password", "Secret123"));
    var wrong = post("/api/v1/auth/login", null, m("email", "waiting@example.com", "password", "Wrong1234"));
    var nobody = post("/api/v1/auth/login/any", null, m("email", "nobody.at.all@example.com", "password", "Secret123"));
    assertThat(waiting.status()).isEqualTo(401);
    assertThat((String) waiting.get("$.code")).isEqualTo((String) wrong.get("$.code")).isEqualTo((String) nobody.get("$.code"));

    // signing up again before confirming: the newest password counts
    post("/api/v1/auth/register", null, m("email", "waiting@example.com", "password", "Newer1234"));
    assertThat(post("/api/v1/auth/verification-email", null, m("email", "waiting@example.com")).status()).isEqualTo(202);
    assertThat(post("/api/v1/auth/verification-email", null, m("email", "nobody@example.com")).status()).isEqualTo(202);
    assertThat(mails("waiting@example.com", "təsdiqləyin")).isEqualTo(3L);
    assertThat(mails("nobody@example.com", "təsdiqləyin")).isZero();

    String link = jdbc.sql("SELECT body FROM email_outbox WHERE to_email = 'waiting@example.com' ORDER BY created_at DESC, id DESC LIMIT 1").query(String.class).single();
    String token = link.substring(link.indexOf("token=") + 6).split("\\s")[0];
    assertThat(post("/api/v1/auth/verify-email", null, m("token", token)).status()).isEqualTo(204);
    var in = post("/api/v1/auth/login", null, m("email", "waiting@example.com", "password", "Newer1234"));
    assertThat(in.status()).isEqualTo(200);
    assertThat((Boolean) in.get("$.me.user.emailVerified")).isTrue();
  }

  @Test
  void anOlderSessionWithoutConfirmationCannotBookOrAsk() {
    var in = registerCustomer("older@example.com", "Secret123", "Köhnə Sessiya");
    jdbc.sql("UPDATE users SET email_verified_at = NULL WHERE email = 'older@example.com'").update();
    String token = in.get("$.accessToken");
    var request = post("/api/v1/public/travel-requests", token, m("categoryId", jdbc.sql("SELECT id::text FROM service_categories LIMIT 1").query(String.class).single(),
        "destinationText", "Qəbələ", "adults", 2, "children", 0, "infants", 0, "contactName", "Köhnə Sessiya", "contactPhone", "0501234567", "consentShare", true));
    assertThat((String) request.get("$.code")).as(request.body()).isEqualTo("EMAIL_NOT_VERIFIED");
  }

  private long mails(String to, String subject) {
    return jdbc.sql("SELECT count(*) FROM email_outbox WHERE to_email = :to AND subject LIKE :s").param("to", to).param("s", "%" + subject + "%").query(Long.class).single();
  }
}
