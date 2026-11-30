package online.aztrip.audit;

import jakarta.servlet.http.HttpServletRequest;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import online.aztrip.common.Ids;
import online.aztrip.security.AuthPrincipal;
import online.aztrip.security.CurrentUser;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/** Append-only audit trail. Writes join the caller's transaction so an action and its record commit together. */
@Slf4j
@Service
@RequiredArgsConstructor
public class AuditService {
  private final JdbcClient jdbc;

  @Transactional(propagation = Propagation.REQUIRED)
  public void log(String action, String entityType, Object entityId, UUID companyId, String detail) {
    write(action, entityType, entityId, companyId, detail, null);
  }

  /** For events that must be kept even if the surrounding transaction rolls back (failed logins, denials). */
  @Transactional(propagation = Propagation.REQUIRES_NEW)
  public void logIndependent(String action, String entityType, Object entityId, UUID companyId, String detail, UUID actor) {
    write(action, entityType, entityId, companyId, detail, actor);
  }

  private void write(String action, String entityType, Object entityId, UUID companyId, String detail, UUID actorOverride) {
    var principal = CurrentUser.optional();
    UUID actor = actorOverride != null ? actorOverride : principal.map(AuthPrincipal::userId).orElse(null);
    String actorType = principal.map(p -> p.type().name()).orElse(null);
    UUID company = companyId != null ? companyId : principal.map(AuthPrincipal::companyId).orElse(null);
    String ip = null;
    String ua = null;
    if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs) {
      HttpServletRequest req = attrs.getRequest();
      ip = req.getRemoteAddr();
      ua = req.getHeader("User-Agent");
      if (ua != null && ua.length() > 300) ua = ua.substring(0, 300);
    }
    jdbc.sql(
            """
            INSERT INTO audit_logs (id, actor_user_id, actor_type, company_id, action, entity_type, entity_id, ip, user_agent, detail)
            VALUES (:id, :actor, :atype, :company, :action, :etype, :eid, :ip, :ua, :detail)
            """)
        .param("id", Ids.next())
        .param("actor", actor)
        .param("atype", actorType)
        .param("company", company)
        .param("action", action)
        .param("etype", entityType)
        .param("eid", entityId == null ? null : entityId.toString())
        .param("ip", ip)
        .param("ua", ua)
        .param("detail", detail)
        .update();
  }
}
