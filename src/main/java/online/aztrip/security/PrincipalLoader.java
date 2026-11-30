package online.aztrip.security;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.time.Duration;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import online.aztrip.identity.UserType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Loads the live state (account status, membership, role permissions) behind a token. A short-lived
 * local cache keeps this off the hot path; changes made through the API evict it immediately.
 */
@Component
@RequiredArgsConstructor
public class PrincipalLoader {
  private final JdbcClient jdbc;
  private final Cache<String, Optional<PrincipalSnapshot>> cache =
      Caffeine.newBuilder().maximumSize(20_000).expireAfterWrite(Duration.ofSeconds(30)).build();

  Optional<PrincipalSnapshot> load(UUID userId, UserType type, UUID companyId, UUID memberId) {
    String key = userId + ":" + type + ":" + memberId;
    return cache.get(key, k -> query(userId, type, companyId, memberId));
  }

  /** Uncached lookup used where freshness matters (login, token refresh). */
  public Optional<PrincipalSnapshot> fresh(UUID userId, UserType type, UUID companyId, UUID memberId) {
    return query(userId, type, companyId, memberId);
  }

  public void evictUser(UUID userId) {
    cache.asMap().keySet().removeIf(k -> k.startsWith(userId.toString()));
  }

  public void evictAll() {
    cache.invalidateAll();
  }

  private Optional<PrincipalSnapshot> query(UUID userId, UserType type, UUID companyId, UUID memberId) {
    return switch (type) {
      case CUSTOMER ->
          jdbc.sql("SELECT id FROM users WHERE id = :id AND user_type = 'CUSTOMER' AND status <> 'DISABLED'")
              .param("id", userId)
              .query((rs, n) -> new PrincipalSnapshot(userId, null, null, "CUSTOMER", Set.of()))
              .optional();
      case BUSINESS -> {
        if (companyId == null || memberId == null) yield Optional.empty();
        var row =
            jdbc.sql(
                    """
                    SELECT c.status AS company_status, r.code AS role_code, r.id AS role_id
                    FROM company_members m
                    JOIN users u ON u.id = m.user_id AND u.status <> 'DISABLED' AND u.user_type = 'BUSINESS'
                    JOIN companies c ON c.id = m.company_id AND c.status <> 'DEACTIVATED'
                    JOIN roles r ON r.id = m.role_id
                    WHERE m.id = :member AND m.company_id = :company AND m.user_id = :user AND m.status = 'ACTIVE'
                    """)
                .param("member", memberId)
                .param("company", companyId)
                .param("user", userId)
                .query((rs, n) -> new String[] {rs.getString("company_status"), rs.getString("role_code"), rs.getString("role_id")})
                .optional();
        if (row.isEmpty()) yield Optional.empty();
        yield Optional.of(
            new PrincipalSnapshot(userId, companyId, row.get()[0], row.get()[1], permissions(UUID.fromString(row.get()[2]))));
      }
      case ADMIN -> {
        var row =
            jdbc.sql(
                    """
                    SELECT r.code AS role_code, r.id AS role_id
                    FROM platform_admins a
                    JOIN users u ON u.id = a.user_id AND u.status <> 'DISABLED' AND u.user_type = 'ADMIN'
                    JOIN roles r ON r.id = a.role_id
                    WHERE a.user_id = :user AND a.status = 'ACTIVE'
                    """)
                .param("user", userId)
                .query((rs, n) -> new String[] {rs.getString("role_code"), rs.getString("role_id")})
                .optional();
        if (row.isEmpty()) yield Optional.empty();
        yield Optional.of(new PrincipalSnapshot(userId, null, null, row.get()[0], permissions(UUID.fromString(row.get()[1]))));
      }
    };
  }

  /** System roles (owner, super admin) always hold every permission of their scope, including future ones. */
  public Set<String> permissions(UUID roleId) {
    return new HashSet<>(
        jdbc.sql(
                """
                SELECT p.code FROM roles r JOIN permissions p ON p.scope = r.scope WHERE r.id = :r AND r.is_system
                UNION
                SELECT permission_code FROM role_permissions WHERE role_id = :r
                """)
            .param("r", roleId)
            .query(String.class)
            .list());
  }
}
