package online.aztrip;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import java.util.Optional;

import online.aztrip.identity.GooglePictureFetcher;
import online.aztrip.identity.GoogleTokenVerifier;
import online.aztrip.identity.GoogleTokenVerifier.GoogleIdentity;
import online.aztrip.support.BaseIT;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

class GoogleSignInIT extends BaseIT {
  @MockitoBean GoogleTokenVerifier google;
  @MockitoBean GooglePictureFetcher pictures;

  private Res signIn(String credential, GoogleIdentity identity) {
    when(google.verify(credential)).thenReturn(identity);
    return post("/api/v1/auth/google", null, m("credential", credential));
  }

  @Test
  void newVisitorGetsAnAccountAndTheSameOneNextTime() {
    var first = signIn("a", new GoogleIdentity("sub-new", "new.google@gmail.com", true, "Nigar Əliyeva", null));
    assertThat(first.status()).isEqualTo(200);
    assertThat((String) first.get("$.session.me.user.fullName")).isEqualTo("Nigar Əliyeva");
    String id = first.get("$.session.me.user.id");
    assertThat(get("/api/v1/auth/me", first.get("$.session.accessToken")).status()).isEqualTo(200);

    // Google's id identifies the person even after the address changes
    var again = signIn("b", new GoogleIdentity("sub-new", "renamed@gmail.com", true, "Nigar", null));
    assertThat((String) again.get("$.session.me.user.id")).isEqualTo(id);

    // a Google account has no password to sign in with
    assertThat((Boolean) again.get("$.session.me.user.hasPassword")).isFalse();
  }

  @Test
  void linkingAnUnverifiedAccountDropsItsPasswordAndSessions() {
    // anyone could have registered this address before its owner arrived
    // a session from before confirmation became mandatory
    var squatter = registerCustomer("owner@gmail.com", "Squatter123", "");
    jdbc.sql("UPDATE users SET email_verified_at = NULL WHERE email = 'owner@gmail.com'").update();
    var owner = signIn("c", new GoogleIdentity("sub-owner", "owner@gmail.com", true, "Owner", null));
    assertThat(owner.status()).isEqualTo(200);
    assertThat((String) owner.get("$.session.me.user.id")).isEqualTo((String) squatter.get("$.me.user.id"));

    assertThat(post("/api/v1/auth/login", null, m("email", "owner@gmail.com", "password", "Squatter123")).status()).isEqualTo(401);
    assertThat(post("/api/v1/auth/refresh", null, m("refreshToken", squatter.get("$.refreshToken"))).status()).isEqualTo(401);
    assertThat(post("/api/v1/auth/refresh", null, m("refreshToken", owner.get("$.session.refreshToken"))).status()).isEqualTo(200);
  }

  @Test
  void addressGoogleCannotVouchForNeedsThePassword() {
    registerCustomer("someone@mail.ru", "Secret123", "");
    var attempt = signIn("d", new GoogleIdentity("sub-other", "someone@mail.ru", false, "X", null));
    assertThat(attempt.status()).isEqualTo(409);
    assertThat(post("/api/v1/auth/login", null, m("email", "someone@mail.ru", "password", "Secret123")).status()).isEqualTo(200);
  }

  @Test
  void googlePhotoIsTakenOverOnceAndStaysRemoved() {
    byte[] png = {(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10, 0, 0, 0, 0};
    when(pictures.fetch("https://lh3.googleusercontent.com/a/me")).thenReturn(Optional.of(png));
    var identity = new GoogleIdentity("sub-photo", "photo.google@gmail.com", true, "Foto", "https://lh3.googleusercontent.com/a/me");

    var first = signIn("p1", identity);
    String photo = first.get("$.session.me.user.avatarFileId");
    assertThat(photo).isNotNull();
    assertThat(get("/api/v1/public/files/" + photo, null).status()).isEqualTo(200);
    assertThat((String) signIn("p2", identity).get("$.session.me.user.avatarFileId")).isEqualTo(photo);

    assertThat(delete("/api/v1/auth/avatar", first.get("$.session.accessToken")).status()).isEqualTo(200);
    assertThat((Object) signIn("p3", identity).get("$.session.me.user.avatarFileId")).isNull();
  }

  @Test
  void aCompanyAddressGoesToTheCompanyPanelInsteadOfGettingASecondAccount() {
    var created = post("/api/v1/admin/companies", adminToken(), m("email", "boss@gmail.com", "password", "Secret123", "fullName", "Rəhbər Şəxs", "phone", "0501234567",
        "legalName", "Google Tur", "brandName", "Google Tur", "voen", "1010101010", "categoryIds", java.util.List.of()));
    assertThat(created.status()).as(created.body()).isEqualTo(201);

    var in = signIn("e", new GoogleIdentity("sub-boss", "boss@gmail.com", true, "Boss", null));
    assertThat(in.status()).as(in.body()).isEqualTo(200);
    assertThat((Object) in.get("$.session")).isNull();
    var session = post("/api/v1/business/auth/handoff", null, m("token", in.get("$.handoff")));
    assertThat(session.status()).isEqualTo(200);
    assertThat((String) session.get("$.me.company.id")).isEqualTo((String) created.get("$.id"));
    assertThat(accounts("boss@gmail.com")).isEqualTo(1L);

    // signing up as a customer with it creates nothing either
    assertThat(post("/api/v1/auth/register", null, m("email", "BOSS@gmail.com", "password", "Other1234")).status()).isEqualTo(202);
    assertThat(accounts("boss@gmail.com")).isEqualTo(1L);
  }

  @Test
  void theAdminAddressDoesNotBecomeACustomer() {
    var in = signIn("f", new GoogleIdentity("sub-admin", "admin@aztrip.test", true, "Admin", null));
    assertThat(in.status()).isEqualTo(409);
    assertThat((String) in.get("$.code")).isEqualTo("ADMIN_ACCOUNT");
    assertThat(accounts("admin@aztrip.test")).isEqualTo(1L);
  }

  @Test
  void aCustomerAddressCannotAlsoBecomeACompany() {
    registerCustomer("onlyone@example.com", "Secret123", "");
    assertThat(post("/api/v1/public/partners/apply", null, m("email", "onlyone@example.com", "password", "Secret123", "fullName", "Bir Hesab", "phone", "0501234567",
        "legalName", "Bir Tur", "brandName", "Bir Tur", "voen", "2020202020", "categoryIds", java.util.List.of())).status()).isEqualTo(201);
    var byAdmin = post("/api/v1/admin/companies", adminToken(), m("email", "onlyone@example.com", "password", "Secret123", "fullName", "Bir Hesab", "phone", "0501234567",
        "legalName", "Bir Tur", "brandName", "Bir Tur", "voen", "3030303030", "categoryIds", java.util.List.of()));
    assertThat((String) byAdmin.get("$.code")).as(byAdmin.body()).isEqualTo("EMAIL_TAKEN");
    assertThat(accounts("onlyone@example.com")).isEqualTo(1L);
    assertThat(jdbc.sql("SELECT count(*) FROM companies WHERE voen IN ('2020202020','3030303030')").query(Long.class).single()).isZero();
  }

  private long accounts(String email) {
    return jdbc.sql("SELECT count(*) FROM users WHERE lower(email) = :e").param("e", email).query(Long.class).single();
  }
}
