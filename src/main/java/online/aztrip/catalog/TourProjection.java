package online.aztrip.catalog;

import java.util.UUID;
import lombok.RequiredArgsConstructor;
import online.aztrip.common.Text;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Keeps the denormalised search columns of a tour (cheapest price, next departure, free seats) in step with
 * its departures, and flips Published / Sold Out / Expired automatically. Runs inside the caller's transaction.
 */
@Component
@RequiredArgsConstructor
public class TourProjection {
  private final JdbcClient jdbc;

  public void refresh(UUID tourId) {
    jdbc.sql(
            """
            WITH open_deps AS (
              SELECT d.id, d.departure_date, CASE WHEN d.departure_date IS NULL THEN 100000 ELSE d.capacity - d.held - d.confirmed END AS free
              FROM tour_departures d
              WHERE d.tour_id = :t AND d.status = 'OPEN' AND (d.departure_date IS NULL OR d.departure_date >= current_date)
            ), prices AS (
              SELECT min(p.amount) AS base
              FROM departure_prices p JOIN open_deps o ON o.id = p.departure_id
              WHERE p.passenger_type IN ('ADULT','PACKAGE')
            )
            UPDATE tours t SET
              next_departure  = (SELECT min(departure_date) FROM open_deps),
              last_departure  = (SELECT max(d.departure_date) FROM tour_departures d WHERE d.tour_id = t.id),
              seats_available = COALESCE((SELECT sum(free) FROM open_deps), 0),
              old_price       = CASE WHEN t.discount_percent > 0 THEN (SELECT base FROM prices) END,
              min_price       = ROUND((SELECT base FROM prices) * (100 - t.discount_percent) / 100, 2),
              min_price_azn   = ROUND((SELECT base FROM prices) * (100 - t.discount_percent) / 100 * (SELECT rate_to_azn FROM currencies WHERE code = t.currency), 2)
            WHERE t.id = :t
            """)
        .param("t", tourId)
        .update();
    // automatic lifecycle for live listings
    jdbc.sql(
            """
            UPDATE tours t SET status = CASE
                WHEN t.status IN ('PUBLISHED','SOLD_OUT','EXPIRED') AND t.next_departure IS NULL
                     AND EXISTS (SELECT 1 FROM tour_departures d WHERE d.tour_id = t.id AND d.status = 'OPEN' AND d.departure_date >= current_date) THEN 'SOLD_OUT'
                WHEN t.status IN ('PUBLISHED','SOLD_OUT') AND t.next_departure IS NULL AND t.seats_available = 0 THEN 'EXPIRED'
                WHEN t.status IN ('PUBLISHED','SOLD_OUT') AND t.seats_available = 0 THEN 'SOLD_OUT'
                WHEN t.status IN ('SOLD_OUT','EXPIRED') AND t.seats_available > 0 AND t.unreviewed_changes = false THEN 'PUBLISHED'
                ELSE t.status END
            WHERE t.id = :t
            """)
        .param("t", tourId)
        .update();
  }

  /** Free text index: title, place, hotel and company, folded so "qebele" finds "Qəbələ". */
  public void refreshSearchText(UUID tourId) {
    String text =
        jdbc.sql(
                """
                SELECT concat_ws(' ', t.title, t.summary, ci.name_az, ci.name_en, co.name_az, co.name_en, t.hotel_name, c.brand_name)
                FROM tours t JOIN companies c ON c.id = t.company_id
                LEFT JOIN cities ci ON ci.id = t.city_id LEFT JOIN countries co ON co.id = t.country_id
                WHERE t.id = :t
                """)
            .param("t", tourId).query(String.class).optional().orElse("");
    jdbc.sql("UPDATE tours SET search_text = :s WHERE id = :t").param("s", Text.fold(text)).param("t", tourId).update();
  }
}
