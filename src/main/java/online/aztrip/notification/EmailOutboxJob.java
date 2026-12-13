package online.aztrip.notification;

import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import online.aztrip.common.AppProperties;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Slf4j
@Component
@RequiredArgsConstructor
public class EmailOutboxJob {
  private record Pending(UUID id, String to, String subject, String body, int attempts) {}

  static final Pattern UNDELIVERABLE = Pattern.compile("(\\.(example|test|invalid|localhost)|@example\\.(com|org|net))\\s*$", Pattern.CASE_INSENSITIVE);

  private final JdbcClient jdbc;
  private final JavaMailSender mail;
  private final AppProperties props;
  private final TransactionTemplate tx;

  @Scheduled(fixedDelay = 15_000, initialDelay = 20_000)
  public void deliver() {
    if (!props.getMail().isEnabled()) return;
    tx.executeWithoutResult(
        status -> {
          List<Pending> batch =
              jdbc.sql(
                      """
                      SELECT id, to_email, subject, body, attempts FROM email_outbox
                      WHERE status = 'PENDING' AND next_attempt_at <= now()
                      ORDER BY next_attempt_at LIMIT 20 FOR UPDATE SKIP LOCKED
                      """)
                  .query((rs, n) -> new Pending(rs.getObject("id", UUID.class), rs.getString("to_email"), rs.getString("subject"), rs.getString("body"), rs.getInt("attempts")))
                  .list();
          for (Pending p : batch) {
            // seed and deleted accounts have addresses that can never receive; sending to them only earns bounces
            if (UNDELIVERABLE.matcher(p.to()).find()) {
              jdbc.sql("UPDATE email_outbox SET status='FAILED', last_error='Reserved test address' WHERE id=:id").param("id", p.id()).update();
              continue;
            }
            try {
              SimpleMailMessage m = new SimpleMailMessage();
              m.setFrom(props.getMail().getFrom());
              m.setTo(p.to());
              m.setSubject(p.subject());
              m.setText(p.body());
              mail.send(m);
              jdbc.sql("UPDATE email_outbox SET status='SENT', sent_at=now(), attempts=attempts+1 WHERE id=:id").param("id", p.id()).update();
            } catch (Exception e) {
              int attempts = p.attempts() + 1;
              String err = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
              jdbc.sql(
                      """
                      UPDATE email_outbox SET attempts = :a, last_error = :err,
                        status = CASE WHEN :a >= 6 THEN 'FAILED' ELSE 'PENDING' END,
                        next_attempt_at = now() + (:a * interval '5 minutes')
                      WHERE id = :id
                      """)
                  .param("a", attempts)
                  .param("err", err.length() > 500 ? err.substring(0, 500) : err)
                  .param("id", p.id())
                  .update();
              log.warn("E-mail delivery failed for {}: {}", p.id(), err);
            }
          }
        });
  }
}
