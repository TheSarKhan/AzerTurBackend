package online.aztrip;

import static org.assertj.core.api.Assertions.assertThat;

import online.aztrip.support.BaseIT;
import org.junit.jupiter.api.Test;

class CustomerDetailsIT extends BaseIT {
  @Test
  void customerFillsAndClearsPersonalDetails() throws Exception {
    String token = post("/api/v1/auth/register", null, m("email", "details@example.com", "password", "Secret123")).get("$.accessToken");

    var start = get("/api/v1/auth/me", token);
    assertThat((Boolean) start.get("$.user.hasPassword")).isTrue();
    assertThat((Boolean) start.get("$.user.googleLinked")).isFalse();
    assertThat((Object) start.get("$.user.birthDate")).isNull();

    // the phone can be added before the name is
    var phone = put("/api/v1/auth/details", token, m("phone", "050 123 45 67"));
    assertThat(phone.status()).isEqualTo(200);
    assertThat((String) phone.get("$.user.phone")).isEqualTo("+994501234567");

    var filled = put("/api/v1/auth/details", token, m("fullName", " Aysel Quliyeva ", "phone", "+994501234567", "birthDate", "1998-04-12", "gender", "FEMALE", "country", "Azərbaycan", "city", "Bakı"));
    assertThat(filled.status()).isEqualTo(200);
    var saved = get("/api/v1/auth/me", token);
    assertThat((String) saved.get("$.user.fullName")).isEqualTo("Aysel Quliyeva");
    assertThat((String) saved.get("$.user.birthDate")).isEqualTo("1998-04-12");
    assertThat((String) saved.get("$.user.gender")).isEqualTo("FEMALE");
    assertThat((String) saved.get("$.user.city")).isEqualTo("Bakı");

    var cleared = put("/api/v1/auth/details", token, m("fullName", "Aysel Quliyeva", "city", "  "));
    assertThat((Object) cleared.get("$.user.city")).isNull();
    assertThat((Object) cleared.get("$.user.birthDate")).isNull();
  }

  @Test
  void rejectsImpossibleValuesAndAnonymousCallers() throws Exception {
    String token = post("/api/v1/auth/register", null, m("email", "bad.details@example.com", "password", "Secret123")).get("$.accessToken");
    assertThat(put("/api/v1/auth/details", token, m("birthDate", "2999-01-01")).status()).isEqualTo(422);
    assertThat(put("/api/v1/auth/details", token, m("birthDate", "1800-01-01")).status()).isEqualTo(422);
    assertThat(put("/api/v1/auth/details", token, m("gender", "OTHER")).status()).isEqualTo(422);
    assertThat(put("/api/v1/auth/details", null, m("city", "Bakı")).status()).isEqualTo(401);
  }
}
