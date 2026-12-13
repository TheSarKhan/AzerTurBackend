package online.aztrip.notification;

import java.util.UUID;
import lombok.RequiredArgsConstructor;
import online.aztrip.common.Ids;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** In-app notifications, fanned out to the people who hold the relevant permission. */
@Service
@RequiredArgsConstructor
public class NotificationService {
  private final JdbcClient jdbc;
  private final EmailService email;

  public void toUser(UUID userId, UUID companyId, String type, String title, String body, String link) {
    jdbc.sql(
            "INSERT INTO notifications (id, user_id, company_id, type, title, body, link) VALUES (:id, :u, :c, :t, :title, :body, :link)")
        .param("id", Ids.next())
        .param("u", userId)
        .param("c", companyId)
        .param("t", type)
        .param("title", title)
        .param("body", body)
        .param("link", link)
        .update();
  }

  /** Notifies every active member of the company whose role holds the permission. */
  public void toCompany(UUID companyId, String permission, String type, String title, String body, String link) {
    jdbc.sql(
            """
            INSERT INTO notifications (id, user_id, company_id, type, title, body, link)
            SELECT gen_random_uuid(), m.user_id, m.company_id, :t, :title, :body, :link
            FROM company_members m
            JOIN role_permissions rp ON rp.role_id = m.role_id AND rp.permission_code = :perm
            WHERE m.company_id = :c AND m.status = 'ACTIVE'
            """)
        .param("t", type)
        .param("title", title)
        .param("body", body)
        .param("link", link)
        .param("perm", permission)
        .param("c", companyId)
        .update();
  }

  public void toCompanyWithEmail(UUID companyId, String permission, String type, String title, String body, String link) {
    toCompany(companyId, permission, type, title, body, link);
    String to = jdbc.sql("SELECT email FROM companies WHERE id = :c").param("c", companyId).query(String.class).optional().orElse(null);
    email.queue(to, title, body + (link == null ? "" : "\n\n" + link));
  }

  /** Like {@link #toAdmins}, and also mails each of them; for things that wait for an administrator's decision. */
  public void toAdminsWithEmail(String permission, String type, String title, String body, String link, String url) {
    toAdmins(permission, type, title, body, link);
    jdbc.sql(
            """
            SELECT u.email FROM platform_admins a
            JOIN users u ON u.id = a.user_id AND u.status <> 'DISABLED'
            JOIN roles r ON r.id = a.role_id
            WHERE a.status = 'ACTIVE' AND (r.is_system OR EXISTS (SELECT 1 FROM role_permissions rp WHERE rp.role_id = r.id AND rp.permission_code = :perm))
            """)
        .param("perm", permission)
        .query(String.class)
        .list()
        .forEach(to -> email.queue(to, "AzTrip: " + title, body + "\n\n" + url));
  }

  /** Notifies platform administrators holding the permission. */
  public void toAdmins(String permission, String type, String title, String body, String link) {
    jdbc.sql(
            """
            INSERT INTO notifications (id, user_id, company_id, type, title, body, link)
            SELECT gen_random_uuid(), a.user_id, NULL, :t, :title, :body, :link
            FROM platform_admins a
            JOIN roles r ON r.id = a.role_id
            WHERE a.status = 'ACTIVE' AND (r.is_system OR EXISTS (SELECT 1 FROM role_permissions rp WHERE rp.role_id = r.id AND rp.permission_code = :perm))
            """)
        .param("t", type)
        .param("title", title)
        .param("body", body)
        .param("link", link)
        .param("perm", permission)
        .update();
  }
}
