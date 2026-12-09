package online.aztrip;

import static org.assertj.core.api.Assertions.assertThat;

import online.aztrip.support.MarketIT;
import org.junit.jupiter.api.Test;

/** Admin lists that include unpublished and inactive records. */
class AdminStage4IT extends MarketIT {
  @Test
  void adminSeesUnpublishedFaqAndInactiveReferenceData() {
    String admin = adminToken();
    var created = post("/api/v1/admin/content/faq", admin, m("locale", "az", "audience", "GENERAL", "question", "Gizli sual?", "answer", "Gizli cavab", "position", 99, "published", false));
    assertThat(created.status()).isEqualTo(201);
    assertThat(get("/api/v1/public/content/faq?locale=az", null).body()).doesNotContain("Gizli sual?");
    var all = get("/api/v1/admin/content/faq", admin);
    assertThat(all.status()).isEqualTo(200);
    assertThat(all.body()).contains("Gizli sual?");
    // a company owner cannot read the admin lists
    String owner = approvedCompany("Stage4 Tur", "x").token();
    assertThat(get("/api/v1/admin/content/faq", owner).status()).isIn(401, 403);
    assertThat(get("/api/v1/admin/reference/countries", owner).status()).isIn(401, 403);

    for (String p : new String[] {"categories", "countries", "cities", "currencies", "config"}) {
      var r = get("/api/v1/admin/reference/" + p, admin);
      assertThat(r.status()).as(p).isEqualTo(200);
      assertThat(r.body()).as(p).isNotEqualTo("[]");
    }
  }

  @Test
  void adminExportsListsAsCsvAndItIsAudited() {
    String admin = adminToken();
    String owner = approvedCompany("Eksport Tur", "x").token();
    for (String t : new String[] {"companies", "customers", "bookings", "commission-records", "audit"}) {
      var r = get("/api/v1/admin/export/" + t, admin);
      assertThat(r.status()).as(t).isEqualTo(200);
      assertThat(r.body()).as(t).startsWith("\uFEFF\"");
      assertThat(get("/api/v1/admin/export/" + t, owner).status()).as(t + " owner").isIn(401, 403);
    }
    assertThat(get("/api/v1/admin/export/companies", admin).body()).contains("Eksport Tur");
    assertThat(jdbc.sql("SELECT count(*) FROM audit_logs WHERE action = 'export.downloaded'").query(Integer.class).single()).isGreaterThanOrEqualTo(5);
  }

  @Test
  void languagesCanBeToggledButTheDefaultStaysActiveAndUnique() {
    String admin = adminToken();
    var all = get("/api/v1/admin/reference/languages", admin);
    assertThat(all.status()).isEqualTo(200);
    assertThat(put("/api/v1/admin/reference/languages/az", admin, m("active", false, "isDefault", true)).status()).isEqualTo(422);
    assertThat(put("/api/v1/admin/reference/languages/az", admin, m("active", true, "isDefault", false)).status()).isEqualTo(422);
    assertThat(put("/api/v1/admin/reference/languages/xx", admin, m("active", true, "isDefault", false)).status()).isEqualTo(404);
    assertThat(put("/api/v1/admin/reference/languages/en", admin, m("active", true, "isDefault", false)).status()).isEqualTo(200);
    assertThat(put("/api/v1/admin/reference/languages/en", admin, m("active", false, "isDefault", false)).status()).isEqualTo(200);
    assertThat(jdbc.sql("SELECT count(*) FROM languages WHERE is_default").query(Integer.class).single()).isEqualTo(1);
  }
}
