package online.aztrip.booking;

import java.time.Instant;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import online.aztrip.catalog.TourProjection;
import online.aztrip.common.ApiException;
import online.aztrip.common.Ids;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Seat accounting. Every change is one conditional UPDATE, so two simultaneous bookings can never take
 * the same last seat; the CHECK constraint on tour_departures is a second line of defence.
 */
@Service
@RequiredArgsConstructor
public class InventoryService {
  private final JdbcClient jdbc;
  private final TourProjection projection;

  /**
   * Records the seats a booking asks for. A request still waiting for the company only checks that they are free;
   * they are taken when it is confirmed.
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public void hold(UUID bookingId, UUID departureId, int seats, Instant expiresAt, boolean confirmedImmediately) {
    if (seats <= 0) return;
    // a dateless (standing) departure has no seats to count: the company decides on each request
    if (jdbc.sql("SELECT departure_date IS NULL FROM tour_departures WHERE id = :d").param("d", departureId).query(Boolean.class).optional().orElse(false)) return;
    String bookable = " WHERE id = :d AND status = 'OPEN' AND departure_date >= current_date AND capacity - held - confirmed >= :s";
    boolean free = confirmedImmediately
        ? jdbc.sql("UPDATE tour_departures SET confirmed = confirmed + :s, updated_at = now()" + bookable).param("s", seats).param("d", departureId).update() > 0
        : jdbc.sql("SELECT 1 FROM tour_departures" + bookable).param("s", seats).param("d", departureId).query(Integer.class).optional().isPresent();
    if (!free) throw ApiException.conflict("NOT_ENOUGH_SEATS", "Seçilmiş tarix üçün kifayət qədər boş yer yoxdur");
    jdbc.sql("INSERT INTO inventory_holds (id, booking_id, departure_id, seats, status, expires_at) VALUES (:id, :b, :d, :s, :st, :e)")
        .param("id", Ids.next()).param("b", bookingId).param("d", departureId).param("s", seats).param("st", confirmedImmediately ? "CONFIRMED" : "ACTIVE")
        .param("e", expiresAt == null || confirmedImmediately ? null : java.sql.Timestamp.from(expiresAt)).update();
    refreshTour(departureId);
  }

  /** Takes the seats of a request the company accepts. */
  @Transactional(propagation = Propagation.MANDATORY)
  public void confirm(UUID bookingId) {
    var hold = jdbc.sql("SELECT departure_id, seats, status FROM inventory_holds WHERE booking_id = :b FOR UPDATE").param("b", bookingId)
        .query((rs, n) -> new Object[] {rs.getObject(1, UUID.class), rs.getInt(2), rs.getString(3)}).optional().orElse(null);
    if (hold == null || !"ACTIVE".equals(hold[2])) return;
    int n = jdbc.sql("UPDATE tour_departures SET confirmed = confirmed + :s, updated_at = now() WHERE id = :d AND capacity - held - confirmed >= :s").param("s", hold[1]).param("d", hold[0]).update();
    if (n == 0) throw ApiException.conflict("NOT_ENOUGH_SEATS", "Bu tarixdə artıq kifayət qədər boş yer qalmayıb");
    jdbc.sql("UPDATE inventory_holds SET status = 'CONFIRMED', expires_at = NULL WHERE booking_id = :b").param("b", bookingId).update();
    refreshTour((UUID) hold[0]);
  }

  /** Gives seats back (cancel, reject, expiry). Safe to call twice. */
  @Transactional(propagation = Propagation.MANDATORY)
  public void release(UUID bookingId, String reason) {
    var hold = jdbc.sql("SELECT departure_id, seats, status FROM inventory_holds WHERE booking_id = :b FOR UPDATE").param("b", bookingId)
        .query((rs, n) -> new Object[] {rs.getObject(1, UUID.class), rs.getInt(2), rs.getString(3)}).optional().orElse(null);
    if (hold == null || "RELEASED".equals(hold[2])) return;
    if ("CONFIRMED".equals(hold[2]))
      jdbc.sql("UPDATE tour_departures SET confirmed = GREATEST(confirmed - :s, 0), updated_at = now() WHERE id = :d").param("s", hold[1]).param("d", hold[0]).update();
    jdbc.sql("UPDATE inventory_holds SET status = 'RELEASED', released_at = now(), release_reason = :r WHERE booking_id = :b").param("r", reason).param("b", bookingId).update();
    refreshTour((UUID) hold[0]);
  }

  private void refreshTour(UUID departureId) {
    UUID tourId = jdbc.sql("SELECT tour_id FROM tour_departures WHERE id = :d").param("d", departureId).query(UUID.class).single();
    projection.refresh(tourId);
  }
}
