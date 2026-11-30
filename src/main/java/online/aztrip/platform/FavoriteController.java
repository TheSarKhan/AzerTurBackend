package online.aztrip.platform;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import online.aztrip.catalog.CatalogDtos.TourCard;
import online.aztrip.catalog.TourQueryService;
import online.aztrip.common.*;
import online.aztrip.security.CurrentUser;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

/** Guests keep favorites in the browser; signed-in customers store them server side and can sync the local list in. */
@RestController
@RequestMapping("/api/v1/me/favorites")
@RequiredArgsConstructor
public class FavoriteController {
  private final JdbcClient jdbc;
  private final TourQueryService tours;

  public record SyncRequest(List<UUID> tourIds) {}

  @GetMapping
  @Transactional(readOnly = true)
  public PageResponse<TourCard> list(@RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
    Paging paging = Paging.of(page, size);
    List<UUID> ids = jdbc.sql("SELECT tour_id FROM favorites WHERE user_id = :u ORDER BY created_at DESC LIMIT :l OFFSET :o").param("u", CurrentUser.userId()).param("l", paging.size()).param("o", paging.offset()).query(UUID.class).list();
    long total = jdbc.sql("SELECT count(*) FROM favorites WHERE user_id = :u").param("u", CurrentUser.userId()).query(Long.class).single();
    return PageResponse.of(tours.cardsFor(ids), paging, total);
  }

  @GetMapping("/ids")
  public List<UUID> ids() {
    return jdbc.sql("SELECT tour_id FROM favorites WHERE user_id = :u ORDER BY created_at DESC LIMIT 1000").param("u", CurrentUser.userId()).query(UUID.class).list();
  }

  @PutMapping("/{tourId}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Transactional
  public void add(@PathVariable UUID tourId) {
    if (jdbc.sql("SELECT 1 FROM tours WHERE id = :t AND status IN ('PUBLISHED','SOLD_OUT')").param("t", tourId).query(Integer.class).optional().isEmpty()) throw ApiException.notFound("TOUR_NOT_FOUND", "Tur tapılmadı");
    int n = jdbc.sql("INSERT INTO favorites (user_id, tour_id) VALUES (:u, :t) ON CONFLICT DO NOTHING").param("u", CurrentUser.userId()).param("t", tourId).update();
    if (n > 0) jdbc.sql("UPDATE tours SET popularity = popularity + 1 WHERE id = :t").param("t", tourId).update();
  }

  @DeleteMapping("/{tourId}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void remove(@PathVariable UUID tourId) {
    jdbc.sql("DELETE FROM favorites WHERE user_id = :u AND tour_id = :t").param("u", CurrentUser.userId()).param("t", tourId).update();
  }

  @PostMapping("/sync")
  @Transactional
  public Map<String, Integer> sync(@RequestBody SyncRequest r) {
    int added = 0;
    if (r.tourIds() != null)
      for (UUID id : r.tourIds().stream().distinct().limit(200).toList())
        added += jdbc.sql("INSERT INTO favorites (user_id, tour_id) SELECT :u, id FROM tours WHERE id = :t AND status IN ('PUBLISHED','SOLD_OUT') ON CONFLICT DO NOTHING").param("u", CurrentUser.userId()).param("t", id).update();
    return Map.of("added", added);
  }
}
