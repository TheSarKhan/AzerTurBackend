package online.aztrip;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import online.aztrip.support.MarketIT;
import org.junit.jupiter.api.Test;

/** A company asks to join with a short form; an admin lets it in. */
class PartnerApplicationIT extends MarketIT {
  @Test
  void applicationGoesStraightToTheAdminAndApprovalOpensThePanel() {
    String voen = "66" + String.format("%08d", System.nanoTime() % 100_000_000L);
    String email = "muraciet" + voen + "@example.com";
    var body = m("email", email, "password", "Secret123", "fullName", "Əli Müraciət", "phone", "0501234567",
        "legalName", "Qısa Yol Tur", "brandName", "Qısa Yol Tur", "voen", voen, "categoryIds", List.of());

    var applied = post("/api/v1/public/partners/apply", null, body);
    assertThat(applied.status()).isEqualTo(201);
    assertThat(applied.body()).doesNotContain("accessToken");
    assertThat((String) applied.get("$.status")).isEqualTo("PENDING_REVIEW");

    // the password from the public form opens nothing until the address is confirmed
    assertThat(post("/api/v1/business/auth/login", null, m("email", email, "password", "Secret123")).status()).isEqualTo(401);
    confirmEmail(email);

    var waiting = post("/api/v1/business/auth/login", null, m("email", email, "password", "Secret123"));
    assertThat(waiting.status()).isEqualTo(200);
    assertThat((String) waiting.get("$.me.company.status")).isEqualTo("PENDING_REVIEW");
    String companyId = waiting.get("$.me.company.id");

    String admin = adminToken();
    assertThat(get("/api/v1/admin/companies?status=PENDING_REVIEW&q=" + voen, admin).body()).contains(companyId);
    assertThat(post("/api/v1/admin/companies/" + companyId + "/review", admin, m("action", "APPROVE")).status()).isEqualTo(200);

    var in = post("/api/v1/business/auth/login", null, m("email", email, "password", "Secret123"));
    assertThat((String) in.get("$.me.company.status")).isEqualTo("APPROVED");
  }

  @Test
  void applicationNeedsAVoen() {
    var r = post("/api/v1/public/partners/apply", null, m("email", "voensiz@example.com", "password", "Secret123", "fullName", "Vöensiz", "phone", "0501234567",
        "legalName", "Vöensiz", "brandName", "Vöensiz"));
    assertThat(r.status()).isEqualTo(422);
  }
}
