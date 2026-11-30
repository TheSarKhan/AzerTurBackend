package online.aztrip.notification;

import java.util.UUID;
import lombok.RequiredArgsConstructor;
import online.aztrip.common.Ids;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** Queues e-mail in the outbox; a background job delivers it, so request handling never waits on SMTP. */
@Service
@RequiredArgsConstructor
public class EmailService {
  private final JdbcClient jdbc;

  public UUID queue(String to, String subject, String body) {
    if (to == null || to.isBlank()) return null;
    UUID id = Ids.next();
    jdbc.sql("INSERT INTO email_outbox (id, to_email, subject, body) VALUES (:id, :to, :subject, :body)")
        .param("id", id)
        .param("to", to.trim())
        .param("subject", subject.length() > 250 ? subject.substring(0, 250) : subject)
        .param("body", body)
        .update();
    return id;
  }
}
