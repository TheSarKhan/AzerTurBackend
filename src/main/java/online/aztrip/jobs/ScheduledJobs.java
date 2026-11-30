package online.aztrip.jobs;

import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import online.aztrip.booking.BookingService;
import online.aztrip.catalog.TourProjection;
import online.aztrip.notification.NotificationService;
import online.aztrip.settlement.SettlementService;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Background housekeeping. Every job takes a PostgreSQL advisory lock for its transaction, so running several
 * application instances never executes the same job twice at the same time.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ScheduledJobs {
  private final JdbcClient jdbc;
  private final TransactionTemplate tx;
  private final BookingService bookings;
  private final TourProjection projection;
  private final NotificationService notifications;
  private final SettlementService settlements;

  private boolean lock(long key) {
    return Boolean.TRUE.equals(jdbc.sql("SELECT pg_try_advisory_xact_lock(:k)").param("k", key).query(Boolean.class).single());
  }

  /** Releases seats of requests the company never confirmed. */
  @Scheduled(fixedDelay = 60_000, initialDelay = 30_000)
  public void expireBookingHolds() {
    run("expire-holds", 9001, () -> {
      List<UUID> ids = jdbc.sql("SELECT id FROM bookings WHERE status IN ('NEW','PENDING_CONFIRMATION') AND hold_expires_at < now() ORDER BY hold_expires_at LIMIT 200").query(UUID.class).list();
      ids.forEach(bookings::expireHold);
      return ids.size();
    });
  }

  /** Warns the company a few hours before a request lapses. */
  @Scheduled(fixedDelay = 300_000, initialDelay = 60_000)
  public void remindExpiringHolds() {
    run("hold-reminders", 9002, () -> {
      var rows = jdbc.sql("SELECT id, company_id, code, service_title FROM bookings WHERE status IN ('NEW','PENDING_CONFIRMATION') AND hold_expires_at > now() AND hold_expires_at < now() + interval '3 hours' AND expiry_reminded_at IS NULL LIMIT 200")
          .query((rs, n) -> new Object[] {rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4)}).list();
      for (Object[] r : rows) {
        notifications.toCompany((UUID) r[1], "bookings.confirm", "booking.expiring", "Rezervasiya sorğusunun müddəti bitmək üzrədir", r[2] + " — " + r[3], "/bookings/" + r[0]);
        jdbc.sql("UPDATE bookings SET expiry_reminded_at = now() WHERE id = :i").param("i", r[0]).update();
      }
      return rows.size();
    });
  }

  /** Confirmed trips start on their date; stale listings are re-evaluated (sold out / expired). */
  @Scheduled(cron = "0 5 0 * * *")
  public void dailyLifecycle() {
    run("daily-lifecycle", 9003, () -> {
      int started = jdbc.sql("UPDATE bookings SET status = 'IN_PROGRESS', updated_at = now() WHERE status = 'CONFIRMED' AND service_date IS NOT NULL AND service_date <= current_date").update();
      List<UUID> tours = jdbc.sql("SELECT id FROM tours WHERE status IN ('PUBLISHED','SOLD_OUT') AND (next_departure IS NULL OR next_departure < current_date)").query(UUID.class).list();
      tours.forEach(projection::refresh);
      int quotations = jdbc.sql("UPDATE quotations SET status = 'EXPIRED', updated_at = now() WHERE status IN ('SENT','VIEWED') AND valid_until < current_date").update();
      int overdue = settlements.markOverdue();
      log.info("daily lifecycle: {} bookings started, {} tours refreshed, {} quotations expired, {} settlements overdue", started, tours.size(), quotations, overdue);
      return started + tours.size() + quotations + overdue;
    });
  }

  @Scheduled(fixedDelay = 600_000, initialDelay = 90_000)
  public void expireTravelRequests() {
    run("expire-requests", 9004, () -> {
      List<UUID> ids = jdbc.sql("UPDATE travel_requests SET status = 'EXPIRED', updated_at = now() WHERE status IN ('OPEN','OFFERS_RECEIVED') AND expires_at < now() RETURNING id").query(UUID.class).list();
      for (UUID id : ids) {
        jdbc.sql("UPDATE request_assignments SET status = 'CLOSED' WHERE request_id = :r").param("r", id).update();
        jdbc.sql("UPDATE request_offers SET status = 'EXPIRED', updated_at = now() WHERE request_id = :r AND status = 'SUBMITTED'").param("r", id).update();
      }
      return ids.size();
    });
  }

  /** Follow-up reminders for leads and tasks. */
  @Scheduled(fixedDelay = 300_000, initialDelay = 120_000)
  public void reminders() {
    run("reminders", 9005, () -> {
      var leads = jdbc.sql("SELECT l.id, l.company_id, l.title, m.user_id FROM leads l LEFT JOIN company_members m ON m.id = l.assigned_member_id WHERE l.status NOT IN ('WON','LOST') AND l.next_follow_up_at <= now() AND (l.follow_up_reminded_at IS NULL OR l.follow_up_reminded_at < l.next_follow_up_at) LIMIT 200")
          .query((rs, n) -> new Object[] {rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getObject(4, UUID.class)}).list();
      for (Object[] r : leads) {
        if (r[3] != null) notifications.toUser((UUID) r[3], (UUID) r[1], "lead.follow_up", "Müraciət üzrə əlaqə vaxtı çatıb", (String) r[2], "/leads/" + r[0]);
        else notifications.toCompany((UUID) r[1], "leads.view", "lead.follow_up", "Müraciət üzrə əlaqə vaxtı çatıb", (String) r[2], "/leads/" + r[0]);
        jdbc.sql("UPDATE leads SET follow_up_reminded_at = now() WHERE id = :i").param("i", r[0]).update();
      }
      var tasks = jdbc.sql("SELECT t.id, t.company_id, t.title, m.user_id FROM tasks t JOIN company_members m ON m.id = t.assignee_member_id WHERE t.completed_at IS NULL AND t.due_at <= now() + interval '1 hour' AND t.reminded_at IS NULL LIMIT 200")
          .query((rs, n) -> new Object[] {rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getObject(4, UUID.class)}).list();
      for (Object[] r : tasks) {
        notifications.toUser((UUID) r[3], (UUID) r[1], "task.due", "Tapşırığın vaxtı çatır", (String) r[2], "/tasks");
        jdbc.sql("UPDATE tasks SET reminded_at = now() WHERE id = :i").param("i", r[0]).update();
      }
      return leads.size() + tasks.size();
    });
  }

  /** Removes data that has outlived its purpose. */
  @Scheduled(cron = "0 30 3 * * *")
  public void cleanup() {
    run("cleanup", 9006, () -> {
      int tokens = jdbc.sql("DELETE FROM refresh_tokens WHERE expires_at < now() - interval '7 days'").update();
      int userTokens = jdbc.sql("DELETE FROM user_tokens WHERE expires_at < now() - interval '7 days'").update();
      int keys = jdbc.sql("DELETE FROM idempotency_keys WHERE created_at < now() - interval '2 days'").update();
      int mail = jdbc.sql("DELETE FROM email_outbox WHERE status = 'SENT' AND sent_at < now() - interval '30 days'").update();
      return tokens + userTokens + keys + mail;
    });
  }

  private void run(String name, long lockKey, java.util.function.Supplier<Integer> job) {
    try {
      Integer n = tx.execute(status -> lock(lockKey) ? job.get() : null);
      if (n != null && n > 0) log.debug("job {} processed {}", name, n);
    } catch (RuntimeException e) {
      log.error("job {} failed", name, e);
    }
  }
}
