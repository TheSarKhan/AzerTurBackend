package online.aztrip;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import online.aztrip.support.MarketIT;
import org.junit.jupiter.api.Test;

/** An administrator manages accounts and opens company accounts; new applications reach the administrators by e-mail. */
class UserAdminIT extends MarketIT {
  private static String unique() {
    return String.format("%08d", System.nanoTime() % 100_000_000L);
  }

  private String register(String email, String password) {
    var r = post("/api/v1/auth/register", null, m("email", email, "password", password, "fullName", "Test Müştəri", "phone", "0501234567"));
    assertThat(r.status()).as(r.body()).isLessThan(300);
    confirmEmail(email);
    return jdbc.sql("SELECT id::text FROM users WHERE email = :e AND user_type = 'CUSTOMER'").param("e", email).query(String.class).single();
  }

  private int signIn(String email, String password) {
    return post("/api/v1/auth/login", null, m("email", email, "password", password)).status();
  }

  @Test
  void passwordStatusAndDeletion() {
    String email = "hesab" + unique() + "@example.com";
    String id = register(email, "Secret123");
    String admin = adminToken();

    assertThat(get("/api/v1/admin/users?type=CUSTOMER&q=" + email, admin).body()).contains(id);

    assertThat(post("/api/v1/admin/users/" + id + "/password", admin, m("password", "qisa")).status()).isEqualTo(422);
    assertThat(post("/api/v1/admin/users/" + id + "/password", admin, m("password", "YeniParol456")).status()).isEqualTo(204);
    assertThat(signIn(email, "Secret123")).isEqualTo(401);
    assertThat(signIn(email, "YeniParol456")).isEqualTo(200);

    assertThat(put("/api/v1/admin/users/" + id + "/status", admin, m("status", "DISABLED")).status()).isEqualTo(204);
    assertThat(signIn(email, "YeniParol456")).isEqualTo(401);
    assertThat(put("/api/v1/admin/users/" + id + "/status", admin, m("status", "ACTIVE")).status()).isEqualTo(204);
    assertThat(signIn(email, "YeniParol456")).isEqualTo(200);

    String moved = "yeni" + email;
    var updated = put("/api/v1/admin/users/" + id, admin, m("fullName", "Yeni Ad", "email", moved, "phone", "0557654321"));
    assertThat(updated.status()).as(updated.body()).isEqualTo(200);
    assertThat((Boolean) updated.get("$.emailVerified")).isFalse();
    // the new address has to be confirmed by the link that was sent to it
    assertThat(signIn(moved, "YeniParol456")).isEqualTo(401);
    confirmEmail(moved);
    assertThat(signIn(moved, "YeniParol456")).isEqualTo(200);

    assertThat(delete("/api/v1/admin/users/" + id, admin).status()).isEqualTo(204);
    assertThat(signIn(moved, "YeniParol456")).isEqualTo(401);
    assertThat(get("/api/v1/admin/users?q=" + moved, admin).body()).doesNotContain(id);
    register(moved, "Secret123"); // the address is free again
  }

  @Test
  void dashboardCountsTouristsWithoutDeletedAccounts() {
    String admin = adminToken();
    var before = get("/api/v1/admin/dashboard", admin);
    int all = before.get("$.customers");
    int added = before.get("$.customerStats.added");
    int verified = before.get("$.customerStats.verified");

    String email = "turist" + unique() + "@example.com";
    String id = register(email, "Secret123");
    var with = get("/api/v1/admin/dashboard", admin);
    assertThat((int) with.get("$.customers")).isEqualTo(all + 1);
    assertThat((int) with.get("$.customerStats.added")).isEqualTo(added + 1);
    assertThat((int) with.get("$.customerStats.verified")).isEqualTo(verified + 1);
    assertThat(with.<List<Integer>>get("$.series[*].signups").stream().mapToInt(Integer::intValue).sum()).isEqualTo(added + 1);
    assertThat(get("/api/v1/admin/customers?q=" + email, admin).body()).contains(id);

    assertThat(delete("/api/v1/admin/users/" + id, admin).status()).isEqualTo(204);
    var after = get("/api/v1/admin/dashboard", admin);
    assertThat((int) after.get("$.customers")).isEqualTo(all);
    assertThat((int) after.get("$.customerStats.added")).isEqualTo(added);
    assertThat(get("/api/v1/admin/customers?size=200", admin).body()).doesNotContain(id);
  }

  @Test
  void ownAccountAndCustomersAreProtected() {
    String admin = adminToken();
    String me = jdbc.sql("SELECT u.id::text FROM users u JOIN platform_admins a ON a.user_id = u.id JOIN roles r ON r.id = a.role_id WHERE r.code = 'SUPER_ADMIN' LIMIT 1").query(String.class).single();
    assertThat(delete("/api/v1/admin/users/" + me, admin).status()).isEqualTo(409);
    assertThat(put("/api/v1/admin/users/" + me + "/status", admin, m("status", "DISABLED")).status()).isEqualTo(409);
    assertThat(get("/api/v1/admin/users", customerToken()).status()).isEqualTo(403);
  }

  @Test
  void adminOpensAnApprovedCompanyAndItsOwnerCannotBeDeletedWhileItWorks() {
    String admin = adminToken();
    String voen = "77" + unique();
    String email = "admin-acdi" + voen + "@example.com";
    var created = post("/api/v1/admin/companies", admin, m("email", email, "password", "Secret123", "fullName", "Rəhbər Şəxs", "phone", "0501234567",
        "legalName", "Hazır Tur", "brandName", "Hazır Tur", "voen", voen, "categoryIds", List.of()));
    assertThat(created.status()).as(created.body()).isEqualTo(201);
    assertThat((String) created.get("$.status")).isEqualTo("APPROVED");
    var in = post("/api/v1/business/auth/login", null, m("email", email, "password", "Secret123"));
    assertThat((String) in.get("$.me.company.status")).isEqualTo("APPROVED");

    String owner = jdbc.sql("SELECT id::text FROM users WHERE email = :e").param("e", email).query(String.class).single();
    var refused = delete("/api/v1/admin/users/" + owner, admin);
    assertThat(refused.status()).isEqualTo(409);
    assertThat(refused.body()).contains("LAST_OWNER");
  }

  @Test
  void newApplicationIsMailedToTheAdministrators() {
    String voen = "88" + unique();
    var applied = post("/api/v1/public/partners/apply", null, m("email", "xeber" + voen + "@example.com", "password", "Secret123", "fullName", "Əli Xəbər",
        "phone", "0501234567", "legalName", "Xəbər Tur", "brandName", "Xəbər " + voen, "voen", voen, "categoryIds", List.of()));
    assertThat(applied.status()).isEqualTo(201);
    long mails = jdbc.sql("SELECT count(*) FROM email_outbox WHERE subject LIKE '%şirkət yoxlama%' AND body LIKE :b")
        .param("b", "Xəbər " + voen + "%").query(Long.class).single();
    assertThat(mails).isGreaterThan(0);
  }
}
