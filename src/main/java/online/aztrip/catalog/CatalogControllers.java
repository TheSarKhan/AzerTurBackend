package online.aztrip.catalog;

import jakarta.validation.Valid;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import online.aztrip.catalog.CatalogDtos.*;
import online.aztrip.common.PageResponse;
import online.aztrip.common.Paging;
import online.aztrip.security.CurrentUser;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

public class CatalogControllers {
  private CatalogControllers() {}

  private static <T> ResponseEntity<T> cached(T body, int seconds) {
    return ResponseEntity.ok().cacheControl(CacheControl.maxAge(java.time.Duration.ofSeconds(seconds)).cachePublic()).body(body);
  }

  @RestController
  @RequestMapping("/api/v1/public")
  @RequiredArgsConstructor
  public static class PublicCatalog {
    private final TourQueryService queries;
    private final PricingService pricing;

    @GetMapping("/home")
    public ResponseEntity<HomeData> home() {
      return cached(queries.home(), 60);
    }

    @GetMapping("/tours")
    public PageResponse<TourCard> search(
        @RequestParam(required = false) String q, @RequestParam(required = false) UUID categoryId, @RequestParam(required = false) String category,
        @RequestParam(required = false) UUID countryId, @RequestParam(required = false) UUID cityId, @RequestParam(required = false) UUID companyId,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateFrom, @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateTo,
        @RequestParam(required = false) Integer travelers, @RequestParam(required = false) BigDecimal budgetMin, @RequestParam(required = false) BigDecimal budgetMax,
        @RequestParam(required = false) Integer minStars, @RequestParam(required = false) List<String> meals, @RequestParam(required = false) Integer durationMin,
        @RequestParam(required = false) Integer durationMax, @RequestParam(required = false) Boolean discount, @RequestParam(required = false) String sort,
        @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
      return queries.search(new SearchParams(q, categoryId, category, countryId, cityId, companyId, dateFrom, dateTo, travelers, budgetMin, budgetMax, minStars, meals, durationMin, durationMax, discount, sort, page, size));
    }

    @GetMapping("/tours/featured")
    public ResponseEntity<List<TourCard>> featured(@RequestParam(defaultValue = "8") int limit) {
      return cached(queries.featured(Math.min(Math.max(limit, 1), 24)), 60);
    }

    @GetMapping("/tours/compare")
    public List<TourDetail> compare(@RequestParam List<String> slugs) {
      return queries.compare(slugs);
    }

    @GetMapping("/tours/{slug}")
    public TourDetail detail(@PathVariable String slug) {
      return queries.detail(slug);
    }

    @GetMapping("/tours/{slug}/similar")
    public List<TourCard> similar(@PathVariable String slug) {
      return queries.similar(queries.detail(slug).id(), 6);
    }

    @PostMapping("/tours/{slug}/quote")
    public Quote quote(@PathVariable String slug, @Valid @RequestBody QuoteRequest r) {
      online.aztrip.common.Travelers.check(r.adults(), r.children(), r.infants());
      return pricing.quote(queries.detail(slug).id(), r);
    }

    @GetMapping("/destinations")
    public ResponseEntity<PageResponse<DestinationCard>> destinations(@RequestParam(required = false) UUID countryId, @RequestParam(required = false) String q,
        @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
      return cached(queries.destinations(countryId, q, Paging.of(page, size)), 60);
    }

    @GetMapping("/destinations/{slug}")
    public ResponseEntity<DestinationDetail> destination(@PathVariable String slug) {
      return cached(queries.destination(slug), 60);
    }
  }

  @RestController
  @RequestMapping("/api/v1/business/tours")
  @RequiredArgsConstructor
  public static class BusinessTours {
    private final TourService service;

    @GetMapping
    @PreAuthorize("hasAuthority('services.view')")
    public PageResponse<TourRow> list(@RequestParam(required = false) String status, @RequestParam(required = false) String q, @RequestParam(required = false) Integer page,
        @RequestParam(required = false) Integer size, @RequestParam(required = false) String sort) {
      return service.list(CurrentUser.companyId(), status, q, Paging.of(page, size), sort);
    }

    @GetMapping("/stats")
    @PreAuthorize("hasAuthority('services.view')")
    public TourStats stats() {
      return service.stats(CurrentUser.companyId());
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('services.create')")
    public TourEditorView create(@Valid @RequestBody TourRequest r) {
      return service.create(CurrentUser.companyId(), r);
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('services.view')")
    public TourEditorView get(@PathVariable UUID id) {
      return service.editor(CurrentUser.companyId(), id);
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('services.update')")
    public TourEditorView update(@PathVariable UUID id, @Valid @RequestBody TourRequest r) {
      return service.updateBase(CurrentUser.companyId(), id, r);
    }

    @PutMapping("/{id}/rooms")
    @PreAuthorize("hasAuthority('services.update')")
    public TourEditorView rooms(@PathVariable UUID id, @Valid @RequestBody List<@Valid RoomRequest> r) {
      return service.replaceRooms(CurrentUser.companyId(), id, r);
    }

    @PutMapping("/{id}/itinerary")
    @PreAuthorize("hasAuthority('services.update')")
    public TourEditorView itinerary(@PathVariable UUID id, @Valid @RequestBody List<@Valid ItineraryRequest> r) {
      return service.replaceItinerary(CurrentUser.companyId(), id, r);
    }

    @PutMapping("/{id}/inclusions")
    @PreAuthorize("hasAuthority('services.update')")
    public TourEditorView inclusions(@PathVariable UUID id, @Valid @RequestBody InclusionsRequest r) {
      return service.replaceInclusions(CurrentUser.companyId(), id, r);
    }

    @PutMapping("/{id}/media")
    @PreAuthorize("hasAuthority('services.update')")
    public TourEditorView media(@PathVariable UUID id, @Valid @RequestBody List<@Valid MediaRequest> r) {
      return service.replaceMedia(CurrentUser.companyId(), id, r);
    }

    @PostMapping("/{id}/departures")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('services.update')")
    public TourEditorView addDeparture(@PathVariable UUID id, @Valid @RequestBody DepartureRequest r) {
      return service.saveDeparture(CurrentUser.companyId(), id, null, r);
    }

    @PostMapping("/{id}/departures/bulk")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('services.update')")
    public BulkDepartureResult addDepartures(@PathVariable UUID id, @Valid @RequestBody BulkDepartureRequest r) {
      return service.addDepartures(CurrentUser.companyId(), id, r);
    }

    @PutMapping("/{id}/departures/{departureId}")
    @PreAuthorize("hasAuthority('services.update')")
    public TourEditorView updateDeparture(@PathVariable UUID id, @PathVariable UUID departureId, @Valid @RequestBody DepartureRequest r) {
      return service.saveDeparture(CurrentUser.companyId(), id, departureId, r);
    }

    @DeleteMapping("/{id}/departures/{departureId}")
    @PreAuthorize("hasAuthority('services.update')")
    public TourEditorView deleteDeparture(@PathVariable UUID id, @PathVariable UUID departureId) {
      return service.deleteDeparture(CurrentUser.companyId(), id, departureId);
    }

    @PostMapping("/{id}/submit")
    @PreAuthorize("hasAuthority('services.submit')")
    public TourEditorView submit(@PathVariable UUID id) {
      CurrentUser.approvedCompanyId();
      return service.submit(CurrentUser.companyId(), id);
    }

    @PostMapping("/{id}/withdraw")
    @PreAuthorize("hasAuthority('services.submit')")
    public TourEditorView withdraw(@PathVariable UUID id) {
      return service.withdraw(CurrentUser.companyId(), id);
    }

    @PostMapping("/{id}/pause")
    @PreAuthorize("hasAuthority('services.submit')")
    public TourEditorView pause(@PathVariable UUID id) {
      return service.pause(CurrentUser.companyId(), id);
    }

    @PostMapping("/{id}/resume")
    @PreAuthorize("hasAuthority('services.submit')")
    public TourEditorView resume(@PathVariable UUID id) {
      CurrentUser.approvedCompanyId();
      return service.resume(CurrentUser.companyId(), id);
    }

    @PostMapping("/{id}/archive")
    @PreAuthorize("hasAuthority('services.delete')")
    public TourEditorView archive(@PathVariable UUID id) {
      return service.archive(CurrentUser.companyId(), id);
    }

    @PostMapping("/{id}/unarchive")
    @PreAuthorize("hasAuthority('services.delete')")
    public TourEditorView unarchive(@PathVariable UUID id) {
      return service.unarchive(CurrentUser.companyId(), id);
    }

    @PostMapping("/{id}/duplicate")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('services.create')")
    public TourEditorView duplicate(@PathVariable UUID id) {
      return service.duplicate(CurrentUser.companyId(), id);
    }
  }

  @RestController
  @RequestMapping("/api/v1/admin/moderation")
  @RequiredArgsConstructor
  public static class AdminModeration {
    private final TourService service;
    private final TourQueryService queries;

    @GetMapping
    @PreAuthorize("hasAuthority('platform.listings.view')")
    public PageResponse<ModerationRow> queue(@RequestParam(required = false) String status, @RequestParam(required = false) String q,
        @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
      return service.moderationQueue(status, q, Paging.of(page, size));
    }

    @GetMapping("/tours/{tourId}")
    @PreAuthorize("hasAuthority('platform.listings.view')")
    public TourDetail preview(@PathVariable UUID tourId) {
      return queries.detailById(tourId);
    }

    @PostMapping("/{id}/decision")
    @PreAuthorize("hasAuthority('platform.listings.moderate')")
    public ModerationRow decide(@PathVariable UUID id, @Valid @RequestBody ModerationDecision r) {
      return service.moderate(id, r.decision(), r.reason());
    }

    @PostMapping("/tours/{tourId}/take-down")
    @PreAuthorize("hasAuthority('platform.listings.moderate')")
    public void takeDown(@PathVariable UUID tourId, @Valid @RequestBody ReasonRequest r) {
      service.adminTakeDown(tourId, r.reason());
    }
  }
}
