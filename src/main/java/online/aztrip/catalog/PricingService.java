package online.aztrip.catalog;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import online.aztrip.catalog.CatalogDtos.*;
import online.aztrip.common.ApiException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** The single place where a price is calculated; bookings store its result as an immutable snapshot. */
@Service
@RequiredArgsConstructor
public class PricingService {
  private final JdbcClient jdbc;

  private record TourInfo(String currency, String priceMode, BigDecimal discount, Integer childPercent, Integer infantPercent) {}

  private record Row(UUID roomId, String type, BigDecimal amount) {}

  public Quote quote(UUID tourId, QuoteRequest r) {
    TourInfo t = jdbc.sql("SELECT currency, price_mode, discount_percent, child_percent, infant_percent FROM tours WHERE id = :t").param("t", tourId)
        .query((rs, n) -> new TourInfo(rs.getString(1), rs.getString(2), rs.getBigDecimal(3), rs.getObject(4, Integer.class), rs.getObject(5, Integer.class))).optional()
        .orElseThrow(() -> ApiException.notFound("TOUR_NOT_FOUND", "Tur tapılmadı"));
    var dep = jdbc.sql("SELECT CASE WHEN departure_date IS NULL THEN 100000 ELSE capacity - held - confirmed END AS free, status, (departure_date IS NULL OR departure_date >= current_date) AS future FROM tour_departures WHERE id = :d AND tour_id = :t")
        .param("d", r.departureId()).param("t", tourId).query((rs, n) -> new Object[] {rs.getInt(1), rs.getString(2), rs.getBoolean(3)}).optional()
        .orElseThrow(() -> ApiException.notFound("DEPARTURE_NOT_FOUND", "Tarix tapılmadı"));
    if (!"OPEN".equals(dep[1]) || !(boolean) dep[2]) throw ApiException.conflict("DEPARTURE_CLOSED", "Bu tarix üçün rezervasiya bağlıdır");
    int adults = r.adults();
    int children = r.children();
    if (adults + children < 1) throw ApiException.invalid("adults", "TRAVELERS_REQUIRED", "Ən azı bir böyük və ya uşaq seçilməlidir");
    if (adults < 1 && children > 0) throw ApiException.invalid("adults", "ADULT_REQUIRED", "Uşaqlar böyük müşayiəti ilə səyahət edir");
    boolean infantsSeat = Boolean.parseBoolean(jdbc.sql("SELECT value FROM system_config WHERE key = 'booking.infants_take_seat'").query(String.class).optional().orElse("false"));
    int seats = adults + children + (infantsSeat ? r.infants() : 0);
    List<Row> rows = jdbc.sql("SELECT room_option_id, passenger_type, amount FROM departure_prices WHERE departure_id = :d").param("d", r.departureId())
        .query((rs, n) -> new Row(rs.getObject(1, UUID.class), rs.getString(2), rs.getBigDecimal(3))).list();
    if (r.roomOptionId() != null) {
      boolean ok = jdbc.sql("SELECT 1 FROM room_options WHERE id = :r AND tour_id = :t").param("r", r.roomOptionId()).param("t", tourId).query(Integer.class).optional().isPresent();
      if (!ok) throw ApiException.invalid("roomOptionId", "ROOM_NOT_FOUND", "Otaq növü tapılmadı");
    }
    List<QuoteLine> lines = new ArrayList<>();
    if ("PER_PACKAGE".equals(t.priceMode())) {
      BigDecimal unit = listed(rows, r.roomOptionId(), "PACKAGE").orElseThrow(PricingService::noPrice);
      int qty = r.packages() == null ? 1 : r.packages();
      lines.add(new QuoteLine("PACKAGE", "Paket", qty, unit, unit.multiply(BigDecimal.valueOf(qty))));
    } else {
      // an amount listed for a child or infant wins; without one they pay the tour's share of this room's adult price
      BigDecimal adult = listed(rows, r.roomOptionId(), "ADULT").orElseThrow(PricingService::noPrice);
      if (adults > 0) lines.add(line("ADULT", "Böyük", adults, adult));
      if (children > 0) lines.add(line("CHILD", "Uşaq", children, listed(rows, r.roomOptionId(), "CHILD").orElseGet(() -> share(adult, t.childPercent(), 100))));
      if (r.infants() > 0) lines.add(line("INFANT", "Körpə", r.infants(), listed(rows, r.roomOptionId(), "INFANT").orElseGet(() -> share(adult, t.infantPercent(), 0))));
    }
    BigDecimal subtotal = lines.stream().map(QuoteLine::total).reduce(BigDecimal.ZERO, BigDecimal::add);
    BigDecimal discount = subtotal.multiply(t.discount()).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
    int free = (int) dep[0];
    return new Quote(t.currency(), lines, subtotal.setScale(2, RoundingMode.HALF_UP), t.discount(), discount, subtotal.subtract(discount).setScale(2, RoundingMode.HALF_UP), seats, free);
  }

  private static QuoteLine line(String kind, String label, int qty, BigDecimal unit) {
    return new QuoteLine(kind, label, qty, unit, unit.multiply(BigDecimal.valueOf(qty)));
  }

  /** Room specific price wins; otherwise the departure's general price applies. */
  private static Optional<BigDecimal> listed(List<Row> rows, UUID room, String type) {
    Optional<BigDecimal> own = room == null ? Optional.empty() : rows.stream().filter(x -> room.equals(x.roomId()) && x.type().equals(type)).map(Row::amount).findFirst();
    return own.or(() -> rows.stream().filter(x -> x.roomId() == null && x.type().equals(type)).map(Row::amount).findFirst());
  }

  private static BigDecimal share(BigDecimal adult, Integer percent, int otherwise) {
    return adult.multiply(BigDecimal.valueOf(percent == null ? otherwise : percent)).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
  }

  private static ApiException noPrice() {
    return ApiException.conflict("PRICE_NOT_AVAILABLE", "Seçilmiş variant üçün qiymət təyin edilməyib");
  }
}
