package online.aztrip.identity;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import online.aztrip.audit.AuditService;
import online.aztrip.common.ApiException;
import online.aztrip.common.PageResponse;
import online.aztrip.common.Paging;
import online.aztrip.common.SqlQuery;
import online.aztrip.common.Text;
import online.aztrip.notification.EmailService;
import online.aztrip.security.CurrentUser;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Account management for platform administrators: every customer, company user and administrator. Accounts of
 * administrators can only be changed by the super admin, and nobody can block or delete themselves here.
 */
@Service
@RequiredArgsConstructor
public class UserAdminService {
  public record AccountRow(
      UUID id, String fullName, String email, String phone, String type, String status, boolean emailVerified, boolean hasPassword,
      boolean locked, String companyName, UUID companyId, String roleName, Instant createdAt, Instant lastLoginAt) {}

  public record AccountUpdate(
      @NotBlank @Size(max = 160) String fullName, @NotBlank @Email @Size(max = 254) String email, @Size(max = 32) String phone) {}

  public record NewPassword(@NotBlank @Size(max = 72) String password) {}

  private record Target(UUID id, String email, String fullName, UserType type, String status) {}

  private static final String COLUMNS =
      """
      u.id, u.full_name, u.email, u.phone, u.user_type, u.status, u.email_verified_at, u.password_hash IS NOT NULL AS has_password,
      COALESCE(u.locked_until > now(), false) AS locked, cm.brand_name, cm.company_id, COALESCE(cm.role_name, ar.name) AS role_name,
      u.created_at, u.last_login_at
      """;

  private static final String FROM =
      """
      users u
      LEFT JOIN LATERAL (
        SELECT c.brand_name, c.id AS company_id, r.name AS role_name FROM company_members m
        JOIN companies c ON c.id = m.company_id JOIN roles r ON r.id = m.role_id
        WHERE m.user_id = u.id ORDER BY (m.status = 'ACTIVE') DESC, m.created_at DESC LIMIT 1) cm ON true
      LEFT JOIN platform_admins pa ON pa.user_id = u.id
      LEFT JOIN roles ar ON ar.id = pa.role_id
      """;

  private final JdbcClient jdbc;
  private final AuthService auth;
  private final EmailService email;
  private final AuditService audit;
  private final PasswordEncoder encoder;

  @Transactional(readOnly = true)
  public PageResponse<AccountRow> list(String q, String type, String status, Paging paging) {
    SqlQuery query = new SqlQuery(COLUMNS, FROM).where("u.deleted_at IS NULL");
    query.whereIf(type, "u.user_type = :type", "type");
    query.whereIf(status, "u.status = :status", "status");
    if (q != null && !q.isBlank())
      query.where(
          "(lower(u.full_name) LIKE :q OR lower(u.email) LIKE :q OR u.phone LIKE :q OR lower(cm.brand_name) LIKE :q)",
          "q", "%" + q.trim().toLowerCase() + "%");
    return query.page(jdbc, paging, "u.created_at DESC, u.id", UserAdminService::row);
  }

  @Transactional
  public AccountRow update(UUID id, AccountUpdate r) {
    Target t = target(id);
    String name = r.fullName().trim();
    AuthService.validateName(name);
    String address = Text.email(r.email());
    boolean newEmail = !address.equalsIgnoreCase(t.email());
    if (newEmail) {
      boolean taken = jdbc.sql("SELECT EXISTS (SELECT 1 FROM users WHERE lower(email) = :e AND user_type = :t AND id <> :id)")
          .param("e", address).param("t", t.type().name()).param("id", id).query(Boolean.class).single();
      if (taken) throw ApiException.conflict("EMAIL_TAKEN", "Bu e-poçt ünvanı artıq qeydiyyatdadır");
    }
    jdbc.sql("UPDATE users SET full_name = :n, email = :e, phone = :p, updated_at = now() WHERE id = :id")
        .param("n", name).param("e", address).param("p", Text.phone(r.phone())).param("id", id).update();
    if (newEmail) {
      // the new address is unproven, and links already sent to the old one must stop working
      jdbc.sql("UPDATE users SET email_verified_at = NULL, google_sub = NULL WHERE id = :id").param("id", id).update();
      jdbc.sql("UPDATE user_tokens SET used_at = now() WHERE user_id = :id AND used_at IS NULL").param("id", id).update();
      auth.sendVerification(id, t.type(), address);
      auth.logoutAll(id);
    }
    audit.log("user.updated", "USER", id, null, newEmail ? "email" : null);
    return one(id);
  }

  @Transactional
  public void setPassword(UUID id, String password) {
    Target t = other(id);
    AuthService.validatePassword(password);
    jdbc.sql("""
        UPDATE users SET password_hash = :h, password_changed_at = now(), failed_login_attempts = 0, locked_until = NULL,
          status = CASE WHEN status = 'PENDING_VERIFICATION' THEN 'ACTIVE' ELSE status END, updated_at = now()
        WHERE id = :id""")
        .param("h", encoder.encode(password)).param("id", id).update();
    // an invitation that was still open is finished by this
    jdbc.sql("UPDATE user_tokens SET used_at = now() WHERE user_id = :id AND kind IN ('INVITE', 'PASSWORD_RESET') AND used_at IS NULL").param("id", id).update();
    jdbc.sql("UPDATE company_members SET status = 'ACTIVE', joined_at = now(), updated_at = now() WHERE user_id = :id AND status = 'INVITED'").param("id", id).update();
    jdbc.sql("UPDATE platform_admins SET status = 'ACTIVE' WHERE user_id = :id AND status = 'INVITED'").param("id", id).update();
    auth.logoutAll(id);
    email.queue(t.email(), "AzTrip: parolunuz dəyişdirildi",
        "Salam " + t.fullName() + ",\n\nHesabınızın parolu AzTrip administratoru tərəfindən dəyişdirildi. Yeni parolu administratordan alın. "
            + "Bu dəyişikliyi gözləmirdinizsə, bizimlə əlaqə saxlayın.");
    audit.log("user.password_set", "USER", id, null, null);
  }

  @Transactional
  public void sendPasswordReset(UUID id) {
    Target t = target(id);
    if ("DISABLED".equals(t.status())) throw ApiException.conflict("ACCOUNT_DISABLED", "Bloklanmış hesaba keçid göndərilmir");
    auth.forgotPassword(t.type(), t.email());
    audit.log("user.password_reset_sent", "USER", id, null, null);
  }

  @Transactional
  public void verifyEmail(UUID id) {
    target(id);
    jdbc.sql("""
        UPDATE users SET email_verified_at = COALESCE(email_verified_at, now()),
          status = CASE WHEN status = 'PENDING_VERIFICATION' THEN 'ACTIVE' ELSE status END, updated_at = now()
        WHERE id = :id""").param("id", id).update();
    audit.log("user.email_verified_manually", "USER", id, null, null);
  }

  @Transactional
  public void setStatus(UUID id, String status) {
    if (!Set.of("ACTIVE", "DISABLED").contains(status)) throw ApiException.invalid("status", "INVALID_STATUS", "Status yanlışdır");
    other(id);
    jdbc.sql("UPDATE users SET status = :s, failed_login_attempts = 0, locked_until = NULL, updated_at = now() WHERE id = :id")
        .param("s", status).param("id", id).update();
    auth.logoutAll(id);
    audit.log("user.status", "USER", id, null, status);
  }

  @Transactional
  public void endSessions(UUID id) {
    other(id);
    auth.logoutAll(id);
    audit.log("user.sessions_ended", "USER", id, null, null);
  }

  /**
   * Removes the person from the account but keeps the row, so bookings and audit records still point somewhere. The
   * e-mail address becomes free to register again.
   */
  @Transactional
  public void delete(UUID id) {
    other(id);
    boolean lastOwner = jdbc.sql("""
        SELECT EXISTS (
          SELECT 1 FROM company_members m JOIN roles r ON r.id = m.role_id AND r.code = 'OWNER'
          JOIN companies c ON c.id = m.company_id AND c.status NOT IN ('DRAFT', 'REJECTED', 'DEACTIVATED')
          WHERE m.user_id = :id AND m.status = 'ACTIVE' AND NOT EXISTS (
            SELECT 1 FROM company_members o JOIN roles orole ON orole.id = o.role_id AND orole.code = 'OWNER'
            WHERE o.company_id = m.company_id AND o.user_id <> :id AND o.status = 'ACTIVE'))""")
        .param("id", id).query(Boolean.class).single();
    if (lastOwner)
      throw ApiException.conflict("LAST_OWNER", "Bu şəxs işləyən şirkətin yeganə rəhbəridir. Əvvəlcə şirkəti rədd edin və ya deaktiv edin.");
    auth.logoutAll(id);
    jdbc.sql("DELETE FROM user_tokens WHERE user_id = :id").param("id", id).update();
    jdbc.sql("DELETE FROM notifications WHERE user_id = :id").param("id", id).update();
    jdbc.sql("DELETE FROM favorites WHERE user_id = :id").param("id", id).update();
    jdbc.sql("UPDATE company_members SET status = 'DISABLED', updated_at = now() WHERE user_id = :id").param("id", id).update();
    jdbc.sql("UPDATE platform_admins SET status = 'DISABLED' WHERE user_id = :id").param("id", id).update();
    jdbc.sql("""
        UPDATE users SET email = 'deleted-' || id || '@deleted.invalid', full_name = 'Silinmiş istifadəçi', phone = NULL, password_hash = NULL,
          google_sub = NULL, avatar_file_id = NULL, mfa_enabled = false, mfa_secret_enc = NULL, email_verified_at = NULL,
          status = 'DISABLED', deleted_at = now(), updated_at = now()
        WHERE id = :id""").param("id", id).update();
    audit.log("user.deleted", "USER", id, null, null);
  }

  private AccountRow one(UUID id) {
    return jdbc.sql("SELECT " + COLUMNS + " FROM " + FROM + " WHERE u.id = :id").param("id", id).query(UserAdminService::row).single();
  }

  private Target target(UUID id) {
    Target t = jdbc.sql("SELECT id, email, full_name, user_type, status FROM users WHERE id = :id AND deleted_at IS NULL")
        .param("id", id)
        .query((rs, n) -> new Target(rs.getObject("id", UUID.class), rs.getString("email"), rs.getString("full_name"), UserType.valueOf(rs.getString("user_type")), rs.getString("status")))
        .optional().orElseThrow(() -> ApiException.notFound("USER_NOT_FOUND", "İstifadəçi tapılmadı"));
    if (t.type() == UserType.ADMIN && !callerIsSuperAdmin())
      throw ApiException.forbidden("SUPER_ADMIN_REQUIRED", "Admin hesablarını yalnız baş admin dəyişə bilər");
    return t;
  }

  /** For actions that would lock the caller out; their own password is changed on the profile page. */
  private Target other(UUID id) {
    if (id.equals(CurrentUser.userId()))
      throw ApiException.conflict("OWN_ACCOUNT", "Öz hesabınız üçün profil səhifəsindən istifadə edin");
    return target(id);
  }

  private boolean callerIsSuperAdmin() {
    return jdbc.sql("SELECT EXISTS (SELECT 1 FROM platform_admins a JOIN roles r ON r.id = a.role_id WHERE a.user_id = :u AND r.code = 'SUPER_ADMIN')")
        .param("u", CurrentUser.userId()).query(Boolean.class).single();
  }

  private static AccountRow row(ResultSet rs, int n) throws SQLException {
    var login = rs.getTimestamp("last_login_at");
    return new AccountRow(
        rs.getObject("id", UUID.class), rs.getString("full_name"), rs.getString("email"), rs.getString("phone"), rs.getString("user_type"),
        rs.getString("status"), rs.getTimestamp("email_verified_at") != null, rs.getBoolean("has_password"), rs.getBoolean("locked"),
        rs.getString("brand_name"), rs.getObject("company_id", UUID.class), rs.getString("role_name"),
        rs.getTimestamp("created_at").toInstant(), login == null ? null : login.toInstant());
  }
}
