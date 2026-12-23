package online.aztrip.catalog;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import lombok.RequiredArgsConstructor;
import online.aztrip.catalog.CatalogDtos.*;
import online.aztrip.common.*;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Public read side: search, detail, comparison, destinations and home page blocks. */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class TourQueryService {
  private final JdbcClient jdbc;
  private final online.aztrip.hotel.HotelService hotels;

  private static final String CARD_SELECT =
      """
      t.id, t.slug, t.title, sc.name_az AS category, co.name_az AS country, ci.name_az AS city, t.duration_days, t.duration_nights, t.hotel_name, t.hotel_stars, t.meal_plan,
      c.brand_name, c.slug AS company_slug, c.logo_file_id, t.min_price, t.old_price, t.currency, t.price_mode, t.discount_percent, t.next_departure, t.seats_available, t.cover_file_id,
      t.transfer_included,
      EXISTS (SELECT 1 FROM promotions p WHERE p.kind = 'SPONSORED_SEARCH' AND p.tour_id = t.id AND p.status = 'ACTIVE' AND now() BETWEEN p.starts_at AND p.ends_at) AS sponsored
      """;
  private static final String CARD_FROM =
      """
      tours t JOIN companies c ON c.id = t.company_id AND c.status = 'APPROVED'
      JOIN service_categories sc ON sc.id = t.category_id
      LEFT JOIN countries co ON co.id = t.country_id LEFT JOIN cities ci ON ci.id = t.city_id
      """;

  private static final RowMapper<TourCard> CARD = (rs, n) ->
      new TourCard(rs.getObject("id", UUID.class), rs.getString("slug"), rs.getString("title"), rs.getString("category"), rs.getString("country"), rs.getString("city"),
          (Integer) rs.getObject("duration_days"), (Integer) rs.getObject("duration_nights"), rs.getString("hotel_name"), (Integer) rs.getObject("hotel_stars"), rs.getString("meal_plan"),
          rs.getString("brand_name"), rs.getString("company_slug"), rs.getObject("logo_file_id", UUID.class), rs.getBigDecimal("min_price"), rs.getBigDecimal("old_price"), rs.getString("currency"),
          "PER_PACKAGE".equals(rs.getString("price_mode")) ? "PACKAGE" : "PERSON", rs.getBigDecimal("discount_percent") == null ? 0 : rs.getBigDecimal("discount_percent").intValue(),
          rs.getObject("next_departure", LocalDate.class), rs.getInt("seats_available"), rs.getObject("cover_file_id", UUID.class), rs.getBoolean("sponsored"), rs.getBoolean("transfer_included"));

  private static final Map<String, String> SORTS = Map.of(
      "price_asc", "t.min_price_azn ASC NULLS LAST, t.id",
      "price_desc", "t.min_price_azn DESC NULLS LAST, t.id",
      "newest", "t.published_at DESC NULLS LAST, t.id",
      "popular", "t.popularity DESC, t.published_at DESC NULLS LAST, t.id",
      "departure", "t.next_departure ASC NULLS LAST, t.id",
      "relevance", "sponsored DESC, t.popularity DESC, t.published_at DESC NULLS LAST, t.id");

  public PageResponse<TourCard> search(SearchParams p) {
    SqlQuery q = new SqlQuery(CARD_SELECT, CARD_FROM).where("t.status = 'PUBLISHED'");
    if (p.q() != null && !p.q().isBlank()) {
      for (String word : Text.fold(p.q()).split("\\s+")) {
        String key = "w" + Math.abs(word.hashCode());
        q.where("t.search_text LIKE :" + key, key, "%" + word.replace("%", "").replace("_", "") + "%");
      }
    }
    q.whereIf(p.categoryId(), "t.category_id = :cat", "cat");
    if (p.categoryCode() != null && !p.categoryCode().isBlank()) q.where("sc.code = :catCode", "catCode", p.categoryCode());
    q.whereIf(p.countryId(), "t.country_id = :country", "country");
    q.whereIf(p.cityId(), "t.city_id = :city", "city");
    q.whereIf(p.companyId(), "t.company_id = :company", "company");
    q.whereIf(p.budgetMin(), "t.min_price_azn >= :bmin", "bmin");
    q.whereIf(p.budgetMax(), "t.min_price_azn <= :bmax", "bmax");
    q.whereIf(p.minStars(), "t.hotel_stars >= :stars", "stars");
    q.whereIf(p.meals(), "t.meal_plan IN (:meals)", "meals");
    q.whereIf(p.durationMin(), "t.duration_days >= :dmin", "dmin");
    q.whereIf(p.durationMax(), "t.duration_days <= :dmax", "dmax");
    if (Boolean.TRUE.equals(p.discount())) q.where("t.discount_percent > 0");
    if (p.dateFrom() != null || p.dateTo() != null || p.travelers() != null) {
      // a dateless tour matches any dates and any party size: the customer sends a request and the company answers
      StringBuilder dep = new StringBuilder("EXISTS (SELECT 1 FROM tour_departures d WHERE d.tour_id = t.id AND d.status = 'OPEN' AND (d.departure_date IS NULL OR (d.departure_date >= current_date");
      if (p.dateFrom() != null) { dep.append(" AND d.departure_date >= :dfrom"); q.param("dfrom", p.dateFrom()); }
      // "to" is the day the traveller wants to be back by, so the whole trip has to fit, not only its first day
      if (p.dateTo() != null) { dep.append(" AND COALESCE(d.return_date, d.departure_date + (GREATEST(COALESCE(t.duration_days, 1), 1) - 1)::int) <= :dto"); q.param("dto", p.dateTo()); }
      if (p.travelers() != null) { dep.append(" AND d.capacity - d.held - d.confirmed >= :pax"); q.param("pax", p.travelers()); }
      q.where(dep.append(")))").toString());
    }
    String order = SORTS.getOrDefault(p.sort() == null ? "relevance" : p.sort(), SORTS.get("relevance"));
    return q.page(jdbc, Paging.of(p.page(), p.size()), order, CARD);
  }

  /** Cards for a set of tours (favorites), in the given order; hidden listings are skipped. */
  public List<TourCard> cardsFor(List<UUID> ids) {
    if (ids.isEmpty()) return List.of();
    List<TourCard> found = jdbc.sql("SELECT " + CARD_SELECT + " FROM " + CARD_FROM + " WHERE t.id IN (:ids) AND t.status IN ('PUBLISHED','SOLD_OUT')").param("ids", ids).query(CARD).list();
    Map<UUID, TourCard> byId = new HashMap<>();
    found.forEach(c -> byId.put(c.id(), c));
    return ids.stream().map(byId::get).filter(Objects::nonNull).toList();
  }

  public List<TourCard> featured(int limit) {
    return jdbc.sql("SELECT " + CARD_SELECT + " FROM " + CARD_FROM
            + " WHERE t.status = 'PUBLISHED' ORDER BY (EXISTS (SELECT 1 FROM promotions p WHERE p.kind = 'FEATURED_TOUR' AND p.tour_id = t.id AND p.status = 'ACTIVE' AND now() BETWEEN p.starts_at AND p.ends_at)) DESC, t.popularity DESC, t.published_at DESC LIMIT :n")
        .param("n", limit).query(CARD).list();
  }

  public List<TourCard> byCategory(String code, int limit) {
    return jdbc.sql("SELECT " + CARD_SELECT + " FROM " + CARD_FROM + " WHERE t.status = 'PUBLISHED' AND sc.code = :code ORDER BY t.popularity DESC, t.published_at DESC LIMIT :n")
        .param("code", code).param("n", limit).query(CARD).list();
  }

  public List<TourCard> similar(UUID tourId, int limit) {
    return jdbc.sql("SELECT " + CARD_SELECT + " FROM " + CARD_FROM
            + " JOIN tours base ON base.id = :id WHERE t.status = 'PUBLISHED' AND t.id <> base.id AND (t.category_id = base.category_id OR t.city_id = base.city_id)"
            + " ORDER BY (t.city_id = base.city_id) DESC, (t.category_id = base.category_id) DESC, t.popularity DESC LIMIT :n")
        .param("id", tourId).param("n", limit).query(CARD).list();
  }

  public TourDetail detail(String slug) {
    UUID id = jdbc.sql("SELECT t.id FROM tours t JOIN companies c ON c.id = t.company_id AND c.status = 'APPROVED' WHERE t.slug = :s AND t.status IN ('PUBLISHED','SOLD_OUT')").param("s", slug)
        .query(UUID.class).optional().orElseThrow(() -> ApiException.notFound("TOUR_NOT_FOUND", "Tur tapılmadı"));
    return detailById(id);
  }

  public TourDetail detailById(UUID id) {
    record Head(UUID id, String slug, String title, String summary, String description, String category, String categoryCode, UUID countryId, String country, UUID cityId, String city, String origin,
        String departurePoint, Integer days, Integer nights, String currency, String priceMode, int discount, String hotel, Integer stars, String meal, String flight, String baggage,
        boolean transferIncl, String transferInfo, String payTerms, String cancelTerms, String status, BigDecimal price, BigDecimal oldPrice, int seats, UUID cover, UUID companyId,
        String companyName, String companySlug, UUID companyLogo, BigDecimal lat, BigDecimal lng, boolean sponsored) {}
    Head h = jdbc.sql(
            """
            SELECT t.*, sc.name_az AS category, sc.code AS category_code, co.name_az AS country, ci.name_az AS city, oc.name_az AS origin, ci.latitude, ci.longitude,
              c.brand_name, c.slug AS company_slug, c.logo_file_id,
              EXISTS (SELECT 1 FROM promotions p WHERE p.kind = 'SPONSORED_SEARCH' AND p.tour_id = t.id AND p.status = 'ACTIVE' AND now() BETWEEN p.starts_at AND p.ends_at) AS sponsored
            FROM tours t JOIN companies c ON c.id = t.company_id JOIN service_categories sc ON sc.id = t.category_id
            LEFT JOIN countries co ON co.id = t.country_id LEFT JOIN cities ci ON ci.id = t.city_id LEFT JOIN cities oc ON oc.id = t.origin_city_id
            WHERE t.id = :id
            """)
        .param("id", id)
        .query((rs, n) -> new Head(rs.getObject("id", UUID.class), rs.getString("slug"), rs.getString("title"), rs.getString("summary"), rs.getString("description"), rs.getString("category"),
            rs.getString("category_code"), rs.getObject("country_id", UUID.class), rs.getString("country"), rs.getObject("city_id", UUID.class), rs.getString("city"), rs.getString("origin"),
            rs.getString("departure_point"), (Integer) rs.getObject("duration_days"), (Integer) rs.getObject("duration_nights"), rs.getString("currency"), rs.getString("price_mode"),
            rs.getBigDecimal("discount_percent").intValue(), rs.getString("hotel_name"), (Integer) rs.getObject("hotel_stars"), rs.getString("meal_plan"), rs.getString("flight_info"),
            rs.getString("baggage_info"), rs.getBoolean("transfer_included"), rs.getString("transfer_info"), rs.getString("payment_terms"), rs.getString("cancellation_terms"),
            rs.getString("status"), rs.getBigDecimal("min_price"), rs.getBigDecimal("old_price"), rs.getInt("seats_available"), rs.getObject("cover_file_id", UUID.class),
            rs.getObject("company_id", UUID.class), rs.getString("brand_name"), rs.getString("company_slug"), rs.getObject("logo_file_id", UUID.class), rs.getBigDecimal("latitude"),
            rs.getBigDecimal("longitude"), rs.getBoolean("sponsored")))
        .optional().orElseThrow(() -> ApiException.notFound("TOUR_NOT_FOUND", "Tur tapılmadı"));
    List<MediaView> media = jdbc.sql("SELECT id, file_id, alt, position FROM tour_media WHERE tour_id = :t ORDER BY position").param("t", id)
        .query((rs, n) -> new MediaView(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getInt(4))).list();
    List<RoomView> rooms = jdbc.sql("SELECT id, name, capacity, description, stars, hotel_id FROM room_options WHERE tour_id = :t ORDER BY position").param("t", id)
        .query((rs, n) -> new RoomView(rs.getObject(1, UUID.class), rs.getString(2), rs.getInt(3), rs.getString(4), rs.getObject(5, Integer.class), rs.getObject(6, UUID.class))).list();
    List<ItineraryView> itinerary = jdbc.sql("SELECT day_number, title, description, meals FROM itinerary_days WHERE tour_id = :t ORDER BY day_number").param("t", id)
        .query((rs, n) -> new ItineraryView(rs.getInt(1), rs.getString(2), rs.getString(3), rs.getString(4))).list();
    List<String> included = jdbc.sql("SELECT text FROM tour_inclusions WHERE tour_id = :t AND kind = 'INCLUDED' ORDER BY position").param("t", id).query(String.class).list();
    List<String> excluded = jdbc.sql("SELECT text FROM tour_inclusions WHERE tour_id = :t AND kind = 'EXCLUDED' ORDER BY position").param("t", id).query(String.class).list();
    Map<UUID, List<PriceRow>> prices = new HashMap<>();
    jdbc.sql("SELECT p.departure_id, p.room_option_id, p.passenger_type, p.amount FROM departure_prices p JOIN tour_departures d ON d.id = p.departure_id WHERE d.tour_id = :t").param("t", id)
        .query((rs, n) -> { prices.computeIfAbsent(rs.getObject(1, UUID.class), k -> new ArrayList<>()).add(new PriceRow(rs.getObject(2, UUID.class), rs.getString(3), rs.getBigDecimal(4))); return 0; }).list();
    List<PublicDeparture> departures = jdbc.sql(
            "SELECT id, departure_date, return_date, CASE WHEN departure_date IS NULL THEN 100000 ELSE capacity - held - confirmed END AS free FROM tour_departures WHERE tour_id = :t AND status = 'OPEN' AND (departure_date IS NULL OR departure_date >= current_date) ORDER BY departure_date NULLS FIRST")
        .param("t", id).query((rs, n) -> new PublicDeparture(rs.getObject(1, UUID.class), rs.getObject(2, LocalDate.class), rs.getObject(3, LocalDate.class), rs.getInt(4), prices.getOrDefault(rs.getObject(1, UUID.class), List.of()))).list();
    return new TourDetail(h.id(), h.slug(), h.title(), h.summary(), h.description(), h.category(), h.categoryCode(), h.countryId(), h.country(), h.cityId(), h.city(), h.origin(), h.departurePoint(), h.days(), h.nights(),
        h.currency(), h.priceMode(), h.discount(), h.hotel(), h.stars(), h.meal(), h.flight(), h.baggage(), h.transferIncl(), h.transferInfo(), h.payTerms(), h.cancelTerms(), h.status(), h.price(), h.oldPrice(),
        h.seats(), h.cover(), media, rooms, itinerary, included, excluded, departures, new CompanyMini(h.companyId(), h.companyName(), h.companySlug(), h.companyLogo(), true), h.sponsored(), h.lat(), h.lng(), hotels.forTour(id));
  }

  public List<TourDetail> compare(List<String> slugs) {
    if (slugs.size() < 2 || slugs.size() > 4) throw ApiException.badRequest("COMPARE_COUNT", "Müqayisə üçün 2–4 tur seçin");
    return slugs.stream().map(this::detail).toList();
  }

  // ---- destinations ----
  private static final String DEST_SELECT =
      """
      ci.id, ci.slug, ci.name_az, co.name_az AS country, ci.country_id, ci.latitude, ci.longitude,
      count(t.id) AS tours, min(t.min_price_azn) AS from_price
      """;

  public PageResponse<DestinationCard> destinations(UUID countryId, String q, Paging paging) {
    SqlQuery query = new SqlQuery(DEST_SELECT,
        "cities ci JOIN countries co ON co.id = ci.country_id JOIN tours t ON t.city_id = ci.id AND t.status = 'PUBLISHED' JOIN companies c ON c.id = t.company_id AND c.status = 'APPROVED'");
    query.whereIf(countryId, "ci.country_id = :country", "country");
    if (q != null && !q.isBlank()) query.where("lower(ci.name_az) LIKE :q", "q", "%" + q.trim().toLowerCase() + "%");
    // aggregate query: count via wrapped select
    String sql = "SELECT " + DEST_SELECT + " FROM cities ci JOIN countries co ON co.id = ci.country_id JOIN tours t ON t.city_id = ci.id AND t.status = 'PUBLISHED' JOIN companies c ON c.id = t.company_id AND c.status = 'APPROVED'"
        + " WHERE (CAST(:country AS uuid) IS NULL OR ci.country_id = CAST(:country AS uuid)) AND (CAST(:q AS text) IS NULL OR lower(ci.name_az) LIKE CAST(:q AS text))"
        + " GROUP BY ci.id, co.name_az ORDER BY count(t.id) DESC, ci.name_az LIMIT :limit OFFSET :offset";
    String qParam = q == null || q.isBlank() ? null : "%" + q.trim().toLowerCase() + "%";
    List<DestinationCard> rows = jdbc.sql(sql).param("country", countryId).param("q", qParam).param("limit", paging.size() + 1).param("offset", paging.offset())
        .query((rs, n) -> new DestinationCard(rs.getObject("id", UUID.class), rs.getString("slug"), rs.getString("name_az"), rs.getString("country"), rs.getObject("country_id", UUID.class),
            rs.getLong("tours"), rs.getBigDecimal("from_price"), rs.getBigDecimal("latitude"), rs.getBigDecimal("longitude"))).list();
    boolean more = rows.size() > paging.size();
    List<DestinationCard> items = more ? rows.subList(0, paging.size()) : rows;
    long total = jdbc.sql("SELECT count(DISTINCT ci.id) FROM cities ci JOIN tours t ON t.city_id = ci.id AND t.status = 'PUBLISHED' JOIN companies c ON c.id = t.company_id AND c.status = 'APPROVED' WHERE (CAST(:country AS uuid) IS NULL OR ci.country_id = CAST(:country AS uuid)) AND (CAST(:q AS text) IS NULL OR lower(ci.name_az) LIKE CAST(:q AS text))")
        .param("country", countryId).param("q", qParam).query(Long.class).single();
    return PageResponse.of(new ArrayList<>(items), paging, total);
  }

  public DestinationDetail destination(String slug) {
    DestinationCard d = jdbc.sql("SELECT " + DEST_SELECT + " FROM cities ci JOIN countries co ON co.id = ci.country_id LEFT JOIN tours t ON t.city_id = ci.id AND t.status = 'PUBLISHED' WHERE ci.slug = :s AND ci.active GROUP BY ci.id, co.name_az")
        .param("s", slug).query((rs, n) -> new DestinationCard(rs.getObject("id", UUID.class), rs.getString("slug"), rs.getString("name_az"), rs.getString("country"), rs.getObject("country_id", UUID.class),
            rs.getLong("tours"), rs.getBigDecimal("from_price"), rs.getBigDecimal("latitude"), rs.getBigDecimal("longitude"))).optional()
        .orElseThrow(() -> ApiException.notFound("DESTINATION_NOT_FOUND", "İstiqamət tapılmadı"));
    List<TourCard> tours = jdbc.sql("SELECT " + CARD_SELECT + " FROM " + CARD_FROM + " WHERE t.status = 'PUBLISHED' AND t.city_id = :c ORDER BY t.popularity DESC, t.published_at DESC LIMIT 12")
        .param("c", d.id()).query(CARD).list();
    return new DestinationDetail(d, tours);
  }

  public HomeData home() {
    List<DestinationCard> destinations = jdbc.sql("SELECT " + DEST_SELECT
            + " FROM cities ci JOIN countries co ON co.id = ci.country_id JOIN tours t ON t.city_id = ci.id AND t.status = 'PUBLISHED' JOIN companies c ON c.id = t.company_id AND c.status = 'APPROVED'"
            + " GROUP BY ci.id, co.name_az ORDER BY ci.popular DESC, count(t.id) DESC LIMIT 8")
        .query((rs, n) -> new DestinationCard(rs.getObject("id", UUID.class), rs.getString("slug"), rs.getString("name_az"), rs.getString("country"), rs.getObject("country_id", UUID.class),
            rs.getLong("tours"), rs.getBigDecimal("from_price"), rs.getBigDecimal("latitude"), rs.getBigDecimal("longitude"))).list();
    List<BannerView> banners = jdbc.sql("SELECT id, title, subtitle, image_file_id, link_url FROM promotions WHERE kind = 'HOME_BANNER' AND status = 'ACTIVE' AND now() BETWEEN starts_at AND ends_at ORDER BY priority DESC, starts_at DESC LIMIT 5")
        .query((rs, n) -> new BannerView(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getObject(4, UUID.class), rs.getString(5), "HOME_BANNER", true)).list();
    return new HomeData(featured(8), byCategory("DOMESTIC_TOUR", 8), byCategory("INTERNATIONAL_TOUR", 8), destinations, banners);
  }
}
