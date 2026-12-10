package online.aztrip;

import static org.assertj.core.api.Assertions.assertThat;

import online.aztrip.support.MarketIT;
import org.junit.jupiter.api.Test;

/** The marketplace sign-in window serves customers and company users. */
class SignInIT extends MarketIT {

  @Test
  void aCompanyUserSignsInOnTheMarketplaceAndLandsInTheCompanyPanel() {
    Company c = approvedCompany("Vahid Giriş Tur", "unused");
    var known = post("/api/v1/auth/check-email", null, m("email", c.email()));
    assertThat((Boolean) known.get("$.exists")).isTrue();
    assertThat((Boolean) known.get("$.hasPassword")).isTrue();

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
  void theSameAddressWithTwoAccountsIsToldApartByThePassword() {
    Company c = approvedCompany("İki Hesab Tur", "unused");
    assertThat(post("/api/v1/auth/register", null, m("email", c.email(), "password", "Customer123", "fullName", "Həm Müştəri")).status()).isEqualTo(201);

    var customer = post("/api/v1/auth/login/any", null, m("email", c.email(), "password", "Customer123"));
    assertThat(customer.status()).isEqualTo(200);
    assertThat((String) customer.get("$.session.me.user.email")).isEqualTo(c.email());
    assertThat((Object) customer.get("$.handoff")).isNull();

    var company = post("/api/v1/auth/login/any", null, m("email", c.email(), "password", "Secret123"));
    assertThat(company.status()).isEqualTo(200);
    assertThat((String) company.get("$.handoff")).isNotBlank();

    // a guess that fits neither counts against both, so the company account cannot be guessed behind the customer one
    assertThat(post("/api/v1/auth/login/any", null, m("email", c.email(), "password", "Wrong1234")).status()).isEqualTo(401);
    assertThat(jdbc.sql("SELECT min(failed_login_attempts) FROM users WHERE email = :e").param("e", c.email()).query(Integer.class).single()).isEqualTo(1);
  }

  @Test
  void theCompanyAccountWinsWhenBothHaveTheSamePassword() {
    Company c = approvedCompany("Eyni Parol Tur", "unused");
    assertThat(post("/api/v1/auth/register", null, m("email", c.email(), "password", "Secret123", "fullName", "Təsadüfi Hesab")).status()).isEqualTo(201);

    var signedIn = post("/api/v1/auth/login/any", null, m("email", c.email(), "password", "Secret123"));
    assertThat(signedIn.status()).isEqualTo(200);
    assertThat((String) signedIn.get("$.handoff")).isNotBlank();
  }
}
