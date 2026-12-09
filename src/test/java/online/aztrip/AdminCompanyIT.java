package online.aztrip;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import online.aztrip.support.MarketIT;
import org.junit.jupiter.api.Test;

/** Admin tools around company registration. */
class AdminCompanyIT extends MarketIT {
  @Test
  void adminCanConfirmTheOwnersEmailByHandAndItIsAudited() {
    String voen = "77" + String.format("%08d", System.nanoTime() % 100_000_000L);
    String email = "qeyd" + voen + "@example.com";
    var reg = post("/api/v1/public/partners/register", null, m("email", email, "password", "Secret123", "fullName", "Rəhbər Əl Təsdiq", "phone", "0501234567", "legalName", "Əl Təsdiq MMC",
        "brandName", "Əl Təsdiq Tur", "voen", voen, "activityType", "TOUR_OPERATOR", "categoryIds", List.of(categoryId("DOMESTIC_TOUR"))));
    assertThat(reg.status()).isEqualTo(201);
    String owner = reg.get("$.accessToken");
    String companyId = reg.get("$.me.company.id");
    String admin = adminToken();

    var before = get("/api/v1/admin/companies/" + companyId, admin);
    assertThat(before.status()).isEqualTo(200);
    assertThat((Boolean) before.get("$.company.emailVerified")).isFalse();
    // a company owner cannot use the admin endpoint
    assertThat(post("/api/v1/admin/companies/" + companyId + "/verify-email", owner, null).status()).isIn(401, 403);

    var ok = post("/api/v1/admin/companies/" + companyId + "/verify-email", admin, null);
    assertThat(ok.status()).isEqualTo(200);
    assertThat((Boolean) ok.get("$.emailVerified")).isTrue();
    assertThat(jdbc.sql("SELECT count(*) FROM audit_logs WHERE action = 'company.email_verified_manually' AND entity_id = :c").param("c", companyId).query(Integer.class).single()).isEqualTo(1);

    // idempotent
    assertThat(post("/api/v1/admin/companies/" + companyId + "/verify-email", admin, null).status()).isEqualTo(200);
  }
}
