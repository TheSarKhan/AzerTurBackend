package online.aztrip.team;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import online.aztrip.audit.AuditService;
import online.aztrip.common.*;
import online.aztrip.identity.AuthService;
import online.aztrip.identity.UserType;
import online.aztrip.notification.NotificationService;
import online.aztrip.security.CurrentUser;
import online.aztrip.security.PrincipalLoader;
import online.aztrip.team.TeamDtos.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Members and roles. companyId == null means the platform (admin) realm, otherwise one company.
 * Callers can never grant a permission they do not hold themselves, so roles cannot be used to escalate.
 */
@Service
@RequiredArgsConstructor
public class TeamService {
  private final JdbcClient jdbc;
  private final AuthService auth;
  private final AuditService audit;
  private final PrincipalLoader loader;
  private final NotificationService notifications;

  private String scope(UUID companyId) {
    return companyId == null ? "PLATFORM" : "COMPANY";
  }

  // ---------- permissions ----------
  @Transactional(readOnly = true)
  public List<PermissionView> permissions(UUID companyId) {
    return jdbc.sql("SELECT code, module, description FROM permissions WHERE scope = :s ORDER BY module, code").param("s", scope(companyId))
        .query((rs, n) -> new PermissionView(rs.getString("code"), rs.getString("module"), rs.getString("description"))).list();
  }

  // ---------- members ----------
  @Transactional(readOnly = true)
  public PageResponse<MemberView> members(UUID companyId, String q, String status, Paging paging) {
    SqlQuery query;
    if (companyId == null) {
      query = new SqlQuery("a.user_id AS member_id, u.id AS user_id, u.full_name, u.email, u.phone, NULL AS job_title, r.id AS role_id, r.name AS role_name, r.code AS role_code, a.status, a.created_at AS joined_at, u.last_login_at",
          "platform_admins a JOIN users u ON u.id = a.user_id JOIN roles r ON r.id = a.role_id");
    } else {
      query = new SqlQuery("m.id AS member_id, u.id AS user_id, u.full_name, u.email, u.phone, m.job_title, r.id AS role_id, r.name AS role_name, r.code AS role_code, m.status, m.joined_at, u.last_login_at",
          "company_members m JOIN users u ON u.id = m.user_id JOIN roles r ON r.id = m.role_id").where("m.company_id = :c", "c", companyId);
    }
    String statusCol = companyId == null ? "a.status" : "m.status";
    query.whereIf(status, statusCol + " = :status", "status");
    if (q != null && !q.isBlank()) query.where("(lower(u.full_name) LIKE :q OR lower(u.email) LIKE :q)", "q", "%" + q.trim().toLowerCase() + "%");
    return query.page(jdbc, paging, "u.full_name ASC, u.id", (rs, n) -> new MemberView(rs.getObject("member_id", UUID.class), rs.getObject("user_id", UUID.class),
        rs.getString("full_name"), rs.getString("email"), rs.getString("phone"), rs.getString("job_title"), rs.getObject("role_id", UUID.class), rs.getString("role_name"),
        rs.getString("role_code"), rs.getString("status"), rs.getTimestamp("joined_at") == null ? null : rs.getTimestamp("joined_at").toInstant(),
        rs.getTimestamp("last_login_at") == null ? null : rs.getTimestamp("last_login_at").toInstant()));
  }

  private void requireRoleInRealm(UUID companyId, UUID roleId) {
    boolean ok = companyId == null
        ? jdbc.sql("SELECT 1 FROM roles WHERE id = :r AND scope = 'PLATFORM' AND company_id IS NULL").param("r", roleId).query(Integer.class).optional().isPresent()
        : jdbc.sql("SELECT 1 FROM roles WHERE id = :r AND company_id = :c").param("r", roleId).param("c", companyId).query(Integer.class).optional().isPresent();
    if (!ok) throw ApiException.invalid("roleId", "ROLE_NOT_FOUND", "Rol tapılmadı");
  }

  private boolean isSystemRole(UUID roleId) {
    return Boolean.TRUE.equals(jdbc.sql("SELECT is_system FROM roles WHERE id = :r").param("r", roleId).query(Boolean.class).optional().orElse(false));
  }

  @Transactional
  public MemberView invite(UUID companyId, InviteRequest r, String companyName) {
    requireRoleInRealm(companyId, r.roleId());
    if (isSystemRole(r.roleId())) throw ApiException.invalid("roleId", "OWNER_ROLE_RESERVED", "Rəhbər rolu təyin edilə bilməz");
    assertCanGrant(r.roleId());
    UserType type = companyId == null ? UserType.ADMIN : UserType.BUSINESS;
    String email = Text.email(r.email());
    UUID userId = jdbc.sql("SELECT id FROM users WHERE lower(email) = :e AND user_type = :t").param("e", email).param("t", type.name()).query(UUID.class).optional().orElse(null);
    boolean created = false;
    if (userId == null) {
      userId = auth.createUser(email, r.fullName(), null, null, type, "PENDING_VERIFICATION");
      created = true;
    }
    UUID memberId = Ids.next();
    if (companyId == null) {
      int exists = jdbc.sql("SELECT count(*) FROM platform_admins WHERE user_id = :u").param("u", userId).query(Integer.class).single();
      if (exists > 0) throw ApiException.conflict("ALREADY_MEMBER", "İstifadəçi artıq admindir");
      jdbc.sql("INSERT INTO platform_admins (user_id, role_id, status, created_by) VALUES (:u, :r, :s, :by)")
          .param("u", userId).param("r", r.roleId()).param("s", created ? "INVITED" : "ACTIVE").param("by", CurrentUser.userId()).update();
      memberId = userId;
    } else {
      int exists = jdbc.sql("SELECT count(*) FROM company_members WHERE company_id = :c AND user_id = :u").param("c", companyId).param("u", userId).query(Integer.class).single();
      if (exists > 0) throw ApiException.conflict("ALREADY_MEMBER", "İstifadəçi artıq əməkdaşdır");
      jdbc.sql("INSERT INTO company_members (id, company_id, user_id, role_id, status, job_title, invited_by, joined_at) VALUES (:id, :c, :u, :r, :s, :j, :by, CASE WHEN :s = 'ACTIVE' THEN now() END)")
          .param("id", memberId).param("c", companyId).param("u", userId).param("r", r.roleId()).param("s", created ? "INVITED" : "ACTIVE")
          .param("j", Text.blankToNull(r.jobTitle())).param("by", CurrentUser.userId()).update();
    }
    if (created) auth.sendInvite(userId, type, email, companyName, companyId == null ? null : companyId.toString());
    else notifications.toUser(userId, companyId, "team.added", companyName + " sizi komandaya əlavə etdi", null, null);
    audit.log("team.invited", companyId == null ? "ADMIN" : "MEMBER", memberId, companyId, email);
    return members(companyId, email, null, Paging.of(1, 1)).items().get(0);
  }

  @Transactional
  public MemberView updateMember(UUID companyId, UUID memberId, UpdateMemberRequest r) {
    UUID userId;
    UUID currentRole;
    if (companyId == null) {
      var row = jdbc.sql("SELECT user_id, role_id FROM platform_admins WHERE user_id = :m").param("m", memberId)
          .query((rs, n) -> new UUID[] {rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)}).optional()
          .orElseThrow(() -> ApiException.notFound("MEMBER_NOT_FOUND", "İstifadəçi tapılmadı"));
      userId = row[0];
      currentRole = row[1];
    } else {
      var row = jdbc.sql("SELECT user_id, role_id FROM company_members WHERE id = :m AND company_id = :c").param("m", memberId).param("c", companyId)
          .query((rs, n) -> new UUID[] {rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)}).optional()
          .orElseThrow(() -> ApiException.notFound("MEMBER_NOT_FOUND", "Əməkdaş tapılmadı"));
      userId = row[0];
      currentRole = row[1];
    }
    boolean owner = isSystemRole(currentRole);
    if (owner && (r.roleId() != null && !r.roleId().equals(currentRole) || r.status() != null && !"ACTIVE".equals(r.status())))
      throw ApiException.conflict("OWNER_PROTECTED", "Rəhbər rolu və statusu dəyişdirilə bilməz");
    if (userId.equals(CurrentUser.userId()) && r.status() != null && !"ACTIVE".equals(r.status()))
      throw ApiException.conflict("SELF_DISABLE", "Özünüzü deaktiv edə bilməzsiniz");
    if (r.roleId() != null && !r.roleId().equals(currentRole)) {
      requireRoleInRealm(companyId, r.roleId());
      if (isSystemRole(r.roleId())) throw ApiException.invalid("roleId", "OWNER_ROLE_RESERVED", "Rəhbər rolu təyin edilə bilməz");
      assertCanGrant(r.roleId());
    }
    if (r.status() != null && !Set.of("ACTIVE", "DISABLED").contains(r.status())) throw ApiException.invalid("status", "INVALID_STATUS", "Status yanlışdır");
    if (companyId == null) {
      jdbc.sql("UPDATE platform_admins SET role_id = COALESCE(:r, role_id), status = COALESCE(:s, status) WHERE user_id = :m").param("r", r.roleId()).param("s", r.status()).param("m", memberId).update();
    } else {
      jdbc.sql("UPDATE company_members SET role_id = COALESCE(:r, role_id), status = COALESCE(:s, status), job_title = COALESCE(:j, job_title), updated_at = now() WHERE id = :m AND company_id = :c")
          .param("r", r.roleId()).param("s", r.status()).param("j", Text.blankToNull(r.jobTitle())).param("m", memberId).param("c", companyId).update();
    }
    if ("DISABLED".equals(r.status())) auth.logoutAll(userId);
    loader.evictUser(userId);
    audit.log("team.updated", companyId == null ? "ADMIN" : "MEMBER", memberId, companyId, r.status() == null ? "role" : r.status());
    String email = jdbc.sql("SELECT email FROM users WHERE id = :u").param("u", userId).query(String.class).single();
    return members(companyId, email, null, Paging.of(1, 1)).items().get(0);
  }

  // ---------- roles ----------
  @Transactional(readOnly = true)
  public List<RoleView> roles(UUID companyId) {
    String where = companyId == null ? "r.scope = 'PLATFORM' AND r.company_id IS NULL" : "r.company_id = :c";
    String members = companyId == null ? "(SELECT count(*) FROM platform_admins a WHERE a.role_id = r.id)" : "(SELECT count(*) FROM company_members m WHERE m.role_id = r.id)";
    var spec = jdbc.sql("SELECT r.id, r.code, r.name, r.description, r.is_system, " + members + " AS members FROM roles r WHERE " + where + " ORDER BY r.is_system DESC, r.name");
    if (companyId != null) spec = spec.param("c", companyId);
    record Row(UUID id, String code, String name, String description, boolean system, int members) {}
    List<Row> rows = spec.query((rs, n) -> new Row(rs.getObject("id", UUID.class), rs.getString("code"), rs.getString("name"), rs.getString("description"), rs.getBoolean("is_system"), rs.getInt("members"))).list();
    return rows.stream().map(r -> new RoleView(r.id(), r.code(), r.name(), r.description(), r.system(), r.members(), loader.permissions(r.id()).stream().sorted().toList())).toList();
  }

  private void validatePermissions(UUID companyId, List<String> codes) {
    Set<String> valid = jdbc.sql("SELECT code FROM permissions WHERE scope = :s").param("s", scope(companyId)).query(String.class).set();
    for (String c : codes) if (!valid.contains(c)) throw ApiException.invalid("permissions", "INVALID_PERMISSION", "Naməlum icazə: " + c);
  }

  private void assertCanGrant(UUID roleId) {
    Set<String> wanted = loader.permissions(roleId);
    assertCanGrant(wanted);
  }

  private void assertCanGrant(Set<String> wanted) {
    for (String p : wanted)
      if (!CurrentUser.has(p)) throw ApiException.forbidden("PERMISSION_ESCALATION", "Özünüzdə olmayan icazəni verə bilməzsiniz");
  }

  @Transactional
  public RoleView createRole(UUID companyId, RoleRequest r) {
    validatePermissions(companyId, r.permissions());
    assertCanGrant(Set.copyOf(r.permissions()));
    String base = Text.slugify(r.name()).toUpperCase().replace('-', '_');
    String code = base;
    int i = 2;
    while (roleCodeExists(companyId, code)) code = base + "_" + i++;
    UUID id = Ids.next();
    jdbc.sql("INSERT INTO roles (id, scope, company_id, code, name, description, is_system, is_template) VALUES (:id, :s, :c, :code, :n, :d, false, false)")
        .param("id", id).param("s", scope(companyId)).param("c", companyId).param("code", code).param("n", r.name().trim()).param("d", Text.blankToNull(r.description())).update();
    savePermissions(id, r.permissions());
    audit.log("role.created", "ROLE", id, companyId, r.name());
    return roles(companyId).stream().filter(x -> x.id().equals(id)).findFirst().orElseThrow();
  }

  private boolean roleCodeExists(UUID companyId, String code) {
    return companyId == null
        ? jdbc.sql("SELECT 1 FROM roles WHERE scope='PLATFORM' AND company_id IS NULL AND code = :c").param("c", code).query(Integer.class).optional().isPresent()
        : jdbc.sql("SELECT 1 FROM roles WHERE company_id = :cid AND code = :c").param("cid", companyId).param("c", code).query(Integer.class).optional().isPresent();
  }

  private void savePermissions(UUID roleId, List<String> codes) {
    jdbc.sql("DELETE FROM role_permissions WHERE role_id = :r").param("r", roleId).update();
    for (String code : codes.stream().distinct().toList())
      jdbc.sql("INSERT INTO role_permissions (role_id, permission_code) VALUES (:r, :p)").param("r", roleId).param("p", code).update();
  }

  @Transactional
  public RoleView updateRole(UUID companyId, UUID roleId, RoleRequest r) {
    requireRoleInRealm(companyId, roleId);
    if (isSystemRole(roleId)) throw ApiException.conflict("SYSTEM_ROLE", "Sistem rolu dəyişdirilə bilməz");
    validatePermissions(companyId, r.permissions());
    assertCanGrant(Set.copyOf(r.permissions()));
    jdbc.sql("UPDATE roles SET name = :n, description = :d, updated_at = now() WHERE id = :id").param("n", r.name().trim()).param("d", Text.blankToNull(r.description())).param("id", roleId).update();
    savePermissions(roleId, r.permissions());
    loader.evictAll();
    audit.log("role.updated", "ROLE", roleId, companyId, r.permissions().stream().collect(Collectors.joining(",")));
    return roles(companyId).stream().filter(x -> x.id().equals(roleId)).findFirst().orElseThrow();
  }

  @Transactional
  public void deleteRole(UUID companyId, UUID roleId) {
    requireRoleInRealm(companyId, roleId);
    if (isSystemRole(roleId)) throw ApiException.conflict("SYSTEM_ROLE", "Sistem rolu silinə bilməz");
    int used = companyId == null
        ? jdbc.sql("SELECT count(*) FROM platform_admins WHERE role_id = :r").param("r", roleId).query(Integer.class).single()
        : jdbc.sql("SELECT count(*) FROM company_members WHERE role_id = :r").param("r", roleId).query(Integer.class).single();
    if (used > 0) throw ApiException.conflict("ROLE_IN_USE", "Rol istifadə olunur, əvvəlcə əməkdaşların rolunu dəyişin");
    jdbc.sql("DELETE FROM roles WHERE id = :r").param("r", roleId).update();
    audit.log("role.deleted", "ROLE", roleId, companyId, null);
  }
}
