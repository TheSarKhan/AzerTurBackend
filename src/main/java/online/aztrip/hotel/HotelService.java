package online.aztrip.hotel;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import online.aztrip.common.ApiException;
import online.aztrip.common.Ids;
import online.aztrip.common.Text;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The shared hotel directory. Anyone can pick a hotel; only the company that added it can change it. */
@Slf4j
@Service
@RequiredArgsConstructor
public class HotelService {
  private final JdbcClient jdbc;
  private final PlaceSearchClient places;
  private final JsonMapper json;

  public record HotelRequest(
      @NotBlank @Size(max = 160) String name,
      @NotNull UUID cityId,
      @Min(1) @Max(5) Integer stars,
      @Size(max = 300) String address,
      @DecimalMin("-90") @DecimalMax("90") BigDecimal latitude,
      @DecimalMin("-180") @DecimalMax("180") BigDecimal longitude,
      @NotNull @Size(max = 10) List<@NotNull UUID> photoFileIds) {}

  public record HotelView(
      UUID id, String name, UUID cityId, String city, Integer stars, String address, BigDecimal latitude, BigDecimal longitude, List<UUID> photoFileIds, boolean editable) {}

  public record Place(String name, String address, BigDecimal latitude, BigDecimal longitude) {}

  private static final String SELECT = "SELECT h.*, ci.name_az AS city FROM hotels h JOIN cities ci ON ci.id = h.city_id ";

  public List<HotelView> search(UUID companyId, String q) {
    String like = q == null || q.isBlank() ? null : "%" + Text.fold(q) + "%";
    return jdbc.sql(SELECT + "WHERE (CAST(:q AS text) IS NULL OR h.search_text LIKE CAST(:q AS text)) ORDER BY h.name LIMIT 20")
        .param("q", like).query((rs, n) -> view(rs, companyId)).list();
  }

  public HotelView get(UUID companyId, UUID id) {
    return jdbc.sql(SELECT + "WHERE h.id = :id").param("id", id).query((rs, n) -> view(rs, companyId)).optional()
        .orElseThrow(() -> ApiException.notFound("HOTEL_NOT_FOUND", "Otel tapılmadı"));
  }

  /** Every hotel a tour refers to, either as its single hotel or as one of its choices. */
  public List<HotelView> forTour(UUID tourId) {
    return jdbc.sql(SELECT + "WHERE h.id IN (SELECT hotel_id FROM tours WHERE id = :t UNION SELECT hotel_id FROM room_options WHERE tour_id = :t) ORDER BY h.name")
        .param("t", tourId).query((rs, n) -> view(rs, null)).list();
  }

  public void requireExists(UUID hotelId) {
    if (hotelId != null && jdbc.sql("SELECT 1 FROM hotels WHERE id = :i").param("i", hotelId).query(Integer.class).optional().isEmpty())
      throw ApiException.invalid("hotelId", "HOTEL_NOT_FOUND", "Otel tapılmadı");
  }

  @Transactional
  public HotelView create(UUID companyId, HotelRequest r) {
    UUID id = Ids.next();
    check(companyId, id, r);
    jdbc.sql("INSERT INTO hotels (id, name, search_text, city_id, stars, address, latitude, longitude, created_by_company_id) VALUES (:id, :n, :s, :c, :st, :a, :lat, :lng, :co)")
        .param("id", id).param("n", r.name().trim()).param("s", Text.fold(r.name())).param("c", r.cityId()).param("st", r.stars())
        .param("a", Text.blankToNull(r.address())).param("lat", r.latitude()).param("lng", r.longitude()).param("co", companyId).update();
    savePhotos(id, r.photoFileIds());
    return get(companyId, id);
  }

  @Transactional
  public HotelView update(UUID companyId, UUID id, HotelRequest r) {
    if (!get(companyId, id).editable()) throw ApiException.forbidden("HOTEL_NOT_YOURS", "Oteli yalnız onu əlavə edən şirkət dəyişə bilər");
    check(companyId, id, r);
    jdbc.sql("UPDATE hotels SET name = :n, search_text = :s, city_id = :c, stars = :st, address = :a, latitude = :lat, longitude = :lng, updated_at = now() WHERE id = :id")
        .param("id", id).param("n", r.name().trim()).param("s", Text.fold(r.name())).param("c", r.cityId()).param("st", r.stars())
        .param("a", Text.blankToNull(r.address())).param("lat", r.latitude()).param("lng", r.longitude()).update();
    savePhotos(id, r.photoFileIds());
    return get(companyId, id);
  }

  /** Looks a hotel up on the map by name, within the chosen city's country. */
  public List<Place> findPlaces(String q, UUID cityId) {
    if (q == null || q.isBlank() || q.length() > 160) throw ApiException.invalid("q", "QUERY_REQUIRED", "Otelin adını yazın");
    record City(String name, String country) {}
    City city = jdbc.sql("SELECT ci.name_en, co.code FROM cities ci JOIN countries co ON co.id = ci.country_id WHERE ci.id = :c").param("c", cityId)
        .query((rs, n) -> new City(rs.getString(1), rs.getString(2))).optional().orElseThrow(() -> ApiException.invalid("cityId", "CITY_NOT_FOUND", "Şəhər tapılmadı"));
    try {
      // with the city first; resort hotels are often filed under a nearby village, so then the name alone
      List<Place> found = parse(places.search(q.trim() + ", " + city.name(), city.country()));
      return found.isEmpty() ? parse(places.search(q.trim(), city.country())) : found;
    } catch (RuntimeException e) {
      log.warn("Place search failed: {}", e.getMessage());
      throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "MAP_UNAVAILABLE", "Xəritə axtarışı hazırda işləmir, nöqtəni əl ilə qoyun");
    }
  }

  private List<Place> parse(String body) {
    List<Place> found = new ArrayList<>();
    for (JsonNode n : json.readTree(body)) {
      String address = n.path("display_name").asString("");
      String name = n.path("name").asString("");
      found.add(new Place(name.isBlank() ? address : name, address.length() > 300 ? address.substring(0, 300) : address,
          new BigDecimal(n.path("lat").asString()).setScale(6, RoundingMode.HALF_UP), new BigDecimal(n.path("lon").asString()).setScale(6, RoundingMode.HALF_UP)));
    }
    return found;
  }

  private void check(UUID companyId, UUID hotelId, HotelRequest r) {
    if ((r.latitude() == null) != (r.longitude() == null)) throw ApiException.invalid("latitude", "INCOMPLETE_LOCATION", "Xəritədə yer tam deyil");
    if (jdbc.sql("SELECT 1 FROM cities WHERE id = :c AND active").param("c", r.cityId()).query(Integer.class).optional().isEmpty())
      throw ApiException.invalid("cityId", "CITY_NOT_FOUND", "Şəhər tapılmadı");
    if (jdbc.sql("SELECT 1 FROM hotels WHERE city_id = :c AND search_text = :s AND id <> :i").param("c", r.cityId()).param("s", Text.fold(r.name())).param("i", hotelId)
        .query(Integer.class).optional().isPresent())
      throw ApiException.conflict("HOTEL_EXISTS", "Bu otel artıq bazada var, siyahıdan seçin");
    for (UUID file : r.photoFileIds()) {
      boolean ok = jdbc.sql("SELECT 1 FROM file_assets WHERE id = :f AND owner_company_id = :c AND visibility = 'PUBLIC' AND deleted_at IS NULL")
          .param("f", file).param("c", companyId).query(Integer.class).optional().isPresent();
      if (!ok) throw ApiException.invalid("photoFileIds", "FILE_NOT_FOUND", "Fayl tapılmadı");
    }
  }

  private void savePhotos(UUID hotelId, List<UUID> files) {
    jdbc.sql("DELETE FROM hotel_photos WHERE hotel_id = :h").param("h", hotelId).update();
    int position = 0;
    for (UUID file : files.stream().distinct().toList())
      jdbc.sql("INSERT INTO hotel_photos (hotel_id, file_id, position) VALUES (:h, :f, :p)").param("h", hotelId).param("f", file).param("p", position++).update();
  }

  private HotelView view(ResultSet rs, UUID companyId) throws SQLException {
    UUID id = rs.getObject("id", UUID.class);
    List<UUID> photos = jdbc.sql("SELECT file_id FROM hotel_photos WHERE hotel_id = :h ORDER BY position").param("h", id).query(UUID.class).list();
    return new HotelView(id, rs.getString("name"), rs.getObject("city_id", UUID.class), rs.getString("city"), rs.getObject("stars", Integer.class), rs.getString("address"),
        rs.getBigDecimal("latitude"), rs.getBigDecimal("longitude"), photos, rs.getObject("created_by_company_id", UUID.class).equals(companyId));
  }
}
