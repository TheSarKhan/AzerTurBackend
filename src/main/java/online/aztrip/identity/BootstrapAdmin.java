package online.aztrip.identity;

import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import online.aztrip.common.AppProperties;
import online.aztrip.common.Ids;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Creates the first super admin from environment variables when the platform has no admin yet. */
@Slf4j
@Component
@RequiredArgsConstructor
public class BootstrapAdmin implements ApplicationRunner {
  private final AppProperties props;
  private final AuthService auth;
  private final JdbcClient jdbc;

  @Override
  @Transactional
  public void run(ApplicationArguments args) {
    var cfg = props.getBootstrapAdmin();
    if (cfg.getEmail() == null || cfg.getEmail().isBlank() || cfg.getPassword() == null || cfg.getPassword().isBlank()) return;
    long admins = jdbc.sql("SELECT count(*) FROM platform_admins").query(Long.class).single();
    if (admins > 0) return;
    UUID role = jdbc.sql("SELECT id FROM roles WHERE scope = 'PLATFORM' AND company_id IS NULL AND code = 'SUPER_ADMIN'").query(UUID.class).single();
    UUID userId = auth.createUser(cfg.getEmail(), cfg.getName(), null, cfg.getPassword(), UserType.ADMIN, "ACTIVE");
    jdbc.sql("UPDATE users SET email_verified_at = now() WHERE id = :u").param("u", userId).update();
    jdbc.sql("INSERT INTO platform_admins (user_id, role_id, status) VALUES (:u, :r, 'ACTIVE')").param("u", userId).param("r", role).update();
    log.info("Bootstrap super admin created: {}", cfg.getEmail());
  }
}
