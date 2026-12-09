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
}
