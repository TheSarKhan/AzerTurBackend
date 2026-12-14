package online.aztrip;

import static org.assertj.core.api.Assertions.assertThat;

import online.aztrip.support.MarketIT;
import org.junit.jupiter.api.Test;

/** The marketplace sign-in window serves customers and company users. */
class SignInIT extends MarketIT {

  @Test
  void aCompanyUserSignsInOnTheMarketplaceAndLandsInTheCompanyPanel() {
    Company c = approvedCompany("Vahid Giriş Tur", "unused");
    var wrong = post("/api/v1/auth/login/any", null, m("email", c.email(), "password", "Wrong1234"));
    assertThat(wrong.status()).isEqualTo(401);

    var signedIn = post("/api/v1/auth/login/any", null, m("email", c.email(), "password", "Secret123"));
    assertThat(signedIn.status()).isEqualTo(200);
    assertThat((Object) signedIn.get("$.session")).isNull();
    String code = signedIn.get("$.handoff");

    var session = post("/api/v1/business/auth/handoff", null, m("token", code));
    assertThat(session.status()).isEqualTo(200);
    assertThat((String) session.get("$.me.company.id")).isEqualTo(c.companyId());
    assertThat(get("/api/v1/business/auth/me", session.get("$.accessToken")).status()).isEqualTo(200);

    // the code works once
    assertThat(post("/api/v1/business/auth/handoff", null, m("token", code)).status()).isEqualTo(400);
  }

  @Test
  void oneAddressHasOneAccountSoAWrongPasswordCountsAgainstTheCompanyOne() {
    Company c = approvedCompany("Bir Hesab Tur", "unused");
    assertThat(post("/api/v1/auth/register", null, m("email", c.email(), "password", "Customer123")).status()).isEqualTo(202);
    assertThat(post("/api/v1/auth/login/any", null, m("email", c.email(), "password", "Customer123")).status()).isEqualTo(401);
    assertThat(jdbc.sql("SELECT count(*) FROM users WHERE email = :e").param("e", c.email()).query(Long.class).single()).isEqualTo(1);
    assertThat(jdbc.sql("SELECT failed_login_attempts FROM users WHERE email = :e").param("e", c.email()).query(Integer.class).single()).isEqualTo(1);
    assertThat((String) post("/api/v1/auth/login/any", null, m("email", c.email(), "password", "Secret123")).get("$.handoff")).isNotBlank();
  }
}
