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
    assertThat((String) first.get("$.me.user.fullName")).isEqualTo("Nigar Əliyeva");
    String id = first.get("$.me.user.id");
    assertThat(get("/api/v1/auth/me", first.get("$.accessToken")).status()).isEqualTo(200);

    // Google's id identifies the person even after the address changes
    var again = signIn("b", new GoogleIdentity("sub-new", "renamed@gmail.com", true, "Nigar", null));
    assertThat((String) again.get("$.me.user.id")).isEqualTo(id);

    var check = post("/api/v1/auth/check-email", null, m("email", "new.google@gmail.com"));
    assertThat((Boolean) check.get("$.exists")).isTrue();
    assertThat((Boolean) check.get("$.hasPassword")).isFalse();
  }

  @Test
  void linkingAnUnverifiedAccountDropsItsPasswordAndSessions() {
    // anyone could have registered this address before its owner arrived
    var squatter = post("/api/v1/auth/register", null, m("email", "owner@gmail.com", "password", "Squatter123"));
    var owner = signIn("c", new GoogleIdentity("sub-owner", "owner@gmail.com", true, "Owner", null));
    assertThat(owner.status()).isEqualTo(200);
    assertThat((String) owner.get("$.me.user.id")).isEqualTo((String) squatter.get("$.me.user.id"));

    assertThat(post("/api/v1/auth/login", null, m("email", "owner@gmail.com", "password", "Squatter123")).status()).isEqualTo(401);
    assertThat(post("/api/v1/auth/refresh", null, m("refreshToken", squatter.get("$.refreshToken"))).status()).isEqualTo(401);
    assertThat(post("/api/v1/auth/refresh", null, m("refreshToken", owner.get("$.refreshToken"))).status()).isEqualTo(200);
  }

  @Test
  void addressGoogleCannotVouchForNeedsThePassword() {
    post("/api/v1/auth/register", null, m("email", "someone@mail.ru", "password", "Secret123"));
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
    String photo = first.get("$.me.user.avatarFileId");
    assertThat(photo).isNotNull();
    assertThat(get("/api/v1/public/files/" + photo, null).status()).isEqualTo(200);
    assertThat((String) signIn("p2", identity).get("$.me.user.avatarFileId")).isEqualTo(photo);

    assertThat(delete("/api/v1/auth/avatar", first.get("$.accessToken")).status()).isEqualTo(200);
    assertThat((Object) signIn("p3", identity).get("$.me.user.avatarFileId")).isNull();
  }
}
