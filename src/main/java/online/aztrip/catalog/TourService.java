package online.aztrip.catalog;

import java.time.Instant;
import java.time.LocalDate;
import java.util.*;
import lombok.RequiredArgsConstructor;
import online.aztrip.audit.AuditService;
import online.aztrip.catalog.CatalogDtos.*;
import online.aztrip.common.*;
import online.aztrip.notification.NotificationService;
import online.aztrip.security.CurrentUser;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Company side catalog management and the admin moderation workflow. */
@Service
@RequiredArgsConstructor
public class TourService {
  private final TourRepository tours;
  private final JdbcClient jdbc;
  private final AuditService audit;
  private final NotificationService notifications;
  private final TourProjection projection;
  private final online.aztrip.hotel.HotelService hotels;
  private final AppProperties props;

  private static final Set<String> MEALS = Set.of("NONE", "RO", "BB", "HB", "FB", "AI", "UAI");
  private static final Set<String> EDITABLE = Set.of("DRAFT", "REVISION_REQUIRED", "REJECTED", "PAUSED", "PUBLISHED", "SOLD_OUT", "EXPIRED");
  private static final Set<String> LIVE = Set.of("PUBLISHED", "SOLD_OUT");

  // ---------------- lookup ----------------
  Tour load(UUID companyId, UUID id) {
    return tours.findByIdAndCompanyId(id, companyId).orElseThrow(() -> ApiException.notFound("TOUR_NOT_FOUND", "Tur tapılmadı"));
  }

  private void requireEditable(Tour t) {
    if (!EDITABLE.contains(t.getStatus()))
      throw ApiException.conflict("TOUR_LOCKED", "Bu statusda tur redaktə edilə bilməz");
  }

  // ---------------- create / update base ----------------
  @Transactional
  public TourEditorView create(UUID companyId, TourRequest r) {
    validate(r);
    Tour t = new Tour();
    t.setCompanyId(companyId);
    t.setStatus("DRAFT");
    t.setSlug(uniqueSlug(r.title()));
    t.setCreatedBy(CurrentUser.userId());
    apply(t, r);
    tours.saveAndFlush(t);
    projection.refreshSearchText(t.getId());
    audit.log("tour.created", "TOUR", t.getId(), companyId, t.getTitle());
    return editor(companyId, t.getId());
  }

  private String uniqueSlug(String title) {
    String base = Text.slugify(title);
    String slug = base;
    while (tours.existsBySlug(slug)) slug = base + "-" + Crypto.randomToken(3).toLowerCase().replaceAll("[^a-z0-9]", "x");
    return slug;
  }

  private void validate(TourRequest r) {
    hotels.requireExists(r.hotelId());
    String mode = jdbc.sql("SELECT mode FROM service_categories WHERE id = :c AND active").param("c", r.categoryId()).query(String.class).optional()
        .orElseThrow(() -> ApiException.invalid("categoryId", "INVALID_CATEGORY", "Kateqoriya tapılmadı"));
    if (!"CATALOG".equals(mode)) throw ApiException.invalid("categoryId", "CATEGORY_NOT_CATALOG", "Bu kateqoriya üçün kataloq elanı yaradıla bilməz, sorğu/təklif əsaslıdır");
    if (jdbc.sql("SELECT 1 FROM currencies WHERE code = :c AND active").param("c", r.currency()).query(Integer.class).optional().isEmpty())
      throw ApiException.invalid("currency", "INVALID_CURRENCY", "Valyuta dəstəklənmir");
    if (r.priceMode() != null && !Set.of("PER_PERSON", "PER_PACKAGE").contains(r.priceMode())) throw ApiException.invalid("priceMode", "INVALID_PRICE_MODE", "Qiymət növü yanlışdır");
    if (r.mealPlan() != null && !r.mealPlan().isBlank() && !MEALS.contains(r.mealPlan())) throw ApiException.invalid("mealPlan", "INVALID_MEAL_PLAN", "Qidalanma növü yanlışdır");
    if (r.cityId() != null && r.countryId() != null) {
      boolean ok = jdbc.sql("SELECT 1 FROM cities WHERE id = :c AND country_id = :k").param("c", r.cityId()).param("k", r.countryId()).query(Integer.class).optional().isPresent();
      if (!ok) throw ApiException.invalid("cityId", "CITY_COUNTRY_MISMATCH", "Şəhər seçilmiş ölkəyə aid deyil");
    }
    if (r.durationDays() != null && r.durationNights() != null && r.durationNights() > r.durationDays())
      throw ApiException.invalid("durationNights", "INVALID_DURATION", "Gecə sayı gün sayından çox ola bilməz");
  }

  private void apply(Tour t, TourRequest r) {
    t.setTitle(r.title().trim());
    t.setCategoryId(r.categoryId());
    t.setSummary(Text.blankToNull(r.summary()));
    t.setDescription(Text.blankToNull(r.description()));
    t.setCountryId(r.countryId());
    t.setCityId(r.cityId());
    t.setOriginCityId(r.originCityId());
    t.setDeparturePoint(Text.blankToNull(r.departurePoint()));
    t.setDurationDays(r.durationDays());
    t.setDurationNights(r.durationNights());
    t.setCurrency(r.currency());
    t.setPriceMode(r.priceMode() == null ? "PER_PERSON" : r.priceMode());
    t.setDiscountPercent(r.discountPercent() == null ? java.math.BigDecimal.ZERO : r.discountPercent());
    t.setHotelName(Text.blankToNull(r.hotelName()));
    t.setHotelStars(r.hotelStars());
    t.setHotelId(r.hotelId());
    t.setChildPercent(r.childPercent());
    t.setInfantPercent(r.infantPercent());
    t.setMealPlan(Text.blankToNull(r.mealPlan()));
    t.setFlightInfo(Text.blankToNull(r.flightInfo()));
    t.setBaggageInfo(Text.blankToNull(r.baggageInfo()));
    t.setTransferIncluded(r.transferIncluded());
    t.setTransferInfo(Text.blankToNull(r.transferInfo()));
    t.setPaymentTerms(Text.blankToNull(r.paymentTerms()));
    t.setCancellationTerms(Text.blankToNull(r.cancellationTerms()));
  }

  private String materialSignature(Tour t) {
    return String.join("|", Objects.toString(t.getTitle()), Objects.toString(t.getSummary()), Objects.toString(t.getDescription()), Objects.toString(t.getCategoryId()),
        Objects.toString(t.getCountryId()), Objects.toString(t.getCityId()), Objects.toString(t.getHotelName()), Objects.toString(t.getHotelStars()), Objects.toString(t.getHotelId()), Objects.toString(t.getMealPlan()),
        Objects.toString(t.getCancellationTerms()), Objects.toString(t.getPaymentTerms()), Objects.toString(t.getFlightInfo()), Objects.toString(t.getDurationDays()), Objects.toString(t.getDurationNights()));
  }

  @Transactional
  public TourEditorView updateBase(UUID companyId, UUID id, TourRequest r) {
    Tour t = load(companyId, id);
    requireEditable(t);
    validate(r);
    boolean currencyChanged = !r.currency().equals(t.getCurrency());
    if (currencyChanged && jdbc.sql("SELECT count(*) FROM bookings WHERE tour_id = :t").param("t", id).query(Long.class).single() > 0)
      throw ApiException.conflict("CURRENCY_LOCKED", "Rezervasiyası olan turun valyutası dəyişdirilə bilməz");
    String requestedMode = r.priceMode() == null ? "PER_PERSON" : r.priceMode();
    if (!requestedMode.equals(t.getPriceMode()) && jdbc.sql("SELECT count(*) FROM tour_departures WHERE tour_id = :t").param("t", id).query(Long.class).single() > 0)
      throw ApiException.conflict("PRICE_MODE_LOCKED", "Qiymət növünü dəyişmək üçün əvvəlcə əlavə edilmiş tarixləri silin");
    String before = materialSignature(t);
    apply(t, r);
    boolean material = !before.equals(materialSignature(t));
    if ("REJECTED".equals(t.getStatus())) {
      t.setStatus("DRAFT");
      t.setStatusReason(null);
    }
    if (material) markMaterialChange(t);
    tours.saveAndFlush(t);
    projection.refresh(id);
    projection.refreshSearchText(id);
    audit.log("tour.updated", "TOUR", id, companyId, material ? "material" : null);
    return editor(companyId, id);
  }

  /** A change to approved content sends a live listing back to moderation; paused/expired ones are flagged until resubmitted. */
  private void markMaterialChange(Tour t) {
    if (LIVE.contains(t.getStatus())) {
      t.setPreviousStatus(t.getStatus());
      t.setStatus("PENDING_REVIEW");
      t.setSubmittedAt(Instant.now());
      jdbc.sql("INSERT INTO moderation_requests (id, target_type, target_id, company_id, resubmission, submitted_by) VALUES (:id, 'TOUR', :t, :c, true, :u)")
          .param("id", Ids.next()).param("t", t.getId()).param("c", t.getCompanyId()).param("u", CurrentUser.userId()).update();
      notifications.toAdmins("platform.listings.moderate", "tour.resubmitted", "Dəyişdirilmiş elan yoxlama gözləyir", t.getTitle(), "/moderation");
      if (props.getDev().isAutoApprove()) autoApprove(t);
    } else if (Set.of("PAUSED", "EXPIRED").contains(t.getStatus())) {
      t.setUnreviewedChanges(true);
    }
  }

  private void autoApprove(Tour t) {
    t.setStatus("PUBLISHED");
    t.setUnreviewedChanges(false);
    if (t.getPublishedAt() == null) t.setPublishedAt(Instant.now());
    jdbc.sql("UPDATE moderation_requests SET status = 'APPROVED', reviewed_at = now(), reason = 'Avtomatik təsdiq (inkişaf konfiqurasiyası)' WHERE target_id = :t AND status = 'PENDING'").param("t", t.getId()).update();
  }

  // ---------------- sections ----------------
  @Transactional
  public TourEditorView replaceRooms(UUID companyId, UUID id, List<RoomRequest> rooms) {
    Tour t = load(companyId, id);
    requireEditable(t);
    Set<UUID> keep = new HashSet<>();
    int pos = 0;
    for (RoomRequest r : rooms) {
      hotels.requireExists(r.hotelId());
      if (r.id() != null && jdbc.sql("SELECT 1 FROM room_options WHERE id = :i AND tour_id = :t").param("i", r.id()).param("t", id).query(Integer.class).optional().isPresent()) {
        jdbc.sql("UPDATE room_options SET name = :n, capacity = :c, description = :d, stars = :s, hotel_id = :h, position = :p WHERE id = :i").param("n", r.name().trim()).param("c", r.capacity())
            .param("d", Text.blankToNull(r.description())).param("s", r.stars()).param("h", r.hotelId()).param("p", pos++).param("i", r.id()).update();
        keep.add(r.id());
      } else {
        UUID rid = Ids.next();
        jdbc.sql("INSERT INTO room_options (id, tour_id, name, capacity, description, stars, hotel_id, position) VALUES (:i, :t, :n, :c, :d, :s, :h, :p)").param("i", rid).param("t", id).param("n", r.name().trim())
            .param("c", r.capacity()).param("d", Text.blankToNull(r.description())).param("s", r.stars()).param("h", r.hotelId()).param("p", pos++).update();
        keep.add(rid);
      }
    }
    // rooms still referenced by existing bookings cannot be deleted
    List<UUID> existing = jdbc.sql("SELECT id FROM room_options WHERE tour_id = :t").param("t", id).query(UUID.class).list();
    for (UUID rid : existing) {
      if (keep.contains(rid)) continue;
      boolean used = jdbc.sql("SELECT 1 FROM bookings WHERE room_option_id = :r LIMIT 1").param("r", rid).query(Integer.class).optional().isPresent();
      if (used) throw ApiException.conflict("ROOM_IN_USE", "Rezervasiyada istifadə olunan otaq növü silinə bilməz");
      jdbc.sql("DELETE FROM room_options WHERE id = :r").param("r", rid).update();
    }
    projection.refresh(id);
    return editor(companyId, id);
  }

  @Transactional
  public TourEditorView replaceItinerary(UUID companyId, UUID id, List<ItineraryRequest> days) {
    Tour t = load(companyId, id);
    requireEditable(t);
    Set<Integer> seen = new HashSet<>();
    for (ItineraryRequest d : days) if (!seen.add(d.dayNumber())) throw ApiException.invalid("itinerary", "DUPLICATE_DAY", "Gün nömrəsi təkrarlanır: " + d.dayNumber());
    String before = signature(jdbc.sql("SELECT day_number || title || coalesce(description,'') || coalesce(meals,'') FROM itinerary_days WHERE tour_id = :t ORDER BY day_number").param("t", id).query(String.class).list());
    jdbc.sql("DELETE FROM itinerary_days WHERE tour_id = :t").param("t", id).update();
    for (ItineraryRequest d : days)
      jdbc.sql("INSERT INTO itinerary_days (id, tour_id, day_number, title, description, meals) VALUES (:i, :t, :n, :ti, :d, :m)").param("i", Ids.next()).param("t", id).param("n", d.dayNumber())
          .param("ti", d.title().trim()).param("d", Text.blankToNull(d.description())).param("m", Text.blankToNull(d.meals())).update();
    String after = signature(days.stream().sorted(Comparator.comparingInt(ItineraryRequest::dayNumber)).map(d -> d.dayNumber() + d.title().trim() + Objects.toString(Text.blankToNull(d.description()), "") + Objects.toString(Text.blankToNull(d.meals()), "")).toList());
    if (!before.equals(after)) materialChange(t);
    return editor(companyId, id);
  }

  @Transactional
  public TourEditorView replaceInclusions(UUID companyId, UUID id, InclusionsRequest r) {
    Tour t = load(companyId, id);
    requireEditable(t);
    String before = signature(jdbc.sql("SELECT kind || text FROM tour_inclusions WHERE tour_id = :t ORDER BY kind, position").param("t", id).query(String.class).list());
    jdbc.sql("DELETE FROM tour_inclusions WHERE tour_id = :t").param("t", id).update();
    int p = 0;
    List<String> after = new ArrayList<>();
    for (String s : r.included()) { insertInclusion(id, "INCLUDED", s, p++); after.add("INCLUDED" + s.trim()); }
    p = 0;
    for (String s : r.excluded()) { insertInclusion(id, "EXCLUDED", s, p++); after.add("EXCLUDED" + s.trim()); }
    if (!before.equals(signature(after))) materialChange(t);
    return editor(companyId, id);
  }

  private void insertInclusion(UUID tourId, String kind, String text, int pos) {
    jdbc.sql("INSERT INTO tour_inclusions (id, tour_id, kind, text, position) VALUES (:i, :t, :k, :x, :p)").param("i", Ids.next()).param("t", tourId).param("k", kind).param("x", text.trim()).param("p", pos).update();
  }

  private static String signature(List<String> parts) {
    return Crypto.sha256(String.join("\u0001", parts.stream().sorted().toList()));
  }

  private void materialChange(Tour t) {
    markMaterialChange(t);
    tours.saveAndFlush(t);
  }

  @Transactional
  public TourEditorView replaceMedia(UUID companyId, UUID id, List<MediaRequest> media) {
    Tour t = load(companyId, id);
    requireEditable(t);
    if (media.size() > 20) throw ApiException.invalid("media", "TOO_MANY_FILES", "Ən çox 20 şəkil əlavə etmək olar");
    for (MediaRequest m : media) {
      boolean ok = jdbc.sql("SELECT 1 FROM file_assets WHERE id = :f AND owner_company_id = :c AND visibility = 'PUBLIC' AND deleted_at IS NULL").param("f", m.fileId()).param("c", companyId).query(Integer.class).optional().isPresent();
      if (!ok) throw ApiException.invalid("media", "FILE_NOT_FOUND", "Fayl tapılmadı");
    }
    jdbc.sql("DELETE FROM tour_media WHERE tour_id = :t").param("t", id).update();
    int pos = 0;
    for (MediaRequest m : media)
      jdbc.sql("INSERT INTO tour_media (id, tour_id, file_id, alt, position) VALUES (:i, :t, :f, :a, :p)").param("i", Ids.next()).param("t", id).param("f", m.fileId()).param("a", Text.blankToNull(m.alt())).param("p", pos++).update();
    t.setCoverFileId(media.isEmpty() ? null : media.get(0).fileId());
    tours.saveAndFlush(t);
    jdbc.sql("UPDATE tours SET cover_file_id = :f WHERE id = :t").param("f", t.getCoverFileId()).param("t", id).update();
    return editor(companyId, id);
  }

  // ---------------- departures ----------------
  @Transactional
  public TourEditorView saveDeparture(UUID companyId, UUID tourId, UUID departureId, DepartureRequest r) {
    Tour t = load(companyId, tourId);
    requireEditable(t);
    if (departureId == null && r.departureDate() != null && r.departureDate().isBefore(LocalDate.now())) throw ApiException.invalid("departureDate", "PAST_DATE", "Keçmiş tarix əlavə etmək olmaz");
    if (r.departureDate() == null && r.returnDate() != null) throw ApiException.invalid("returnDate", "INVALID_RETURN", "Tarixsiz xidmətdə qayıdış tarixi olmur");
    if (r.departureDate() != null && r.returnDate() != null && r.returnDate().isBefore(r.departureDate())) throw ApiException.invalid("returnDate", "INVALID_RETURN", "Qayıdış tarixi yola düşmədən əvvəl ola bilməz");
    if (r.status() != null && !Set.of("OPEN", "CLOSED").contains(r.status())) throw ApiException.invalid("status", "INVALID_STATUS", "Status yanlışdır");
    validatePrices(t, tourId, r.prices());
    UUID id = departureId;
    boolean standing = r.departureDate() == null;
    int capacity = standing ? 0 : r.capacity();
    if (id == null) {
      if (standing && jdbc.sql("SELECT 1 FROM tour_departures WHERE tour_id = :t AND departure_date IS NULL").param("t", tourId).query(Integer.class).optional().isPresent())
        throw ApiException.conflict("OPEN_DATES_EXIST", "Bu xidmətin tarixsiz qiyməti artıq var, onu redaktə edin");
      id = Ids.next();
      jdbc.sql("INSERT INTO tour_departures (id, tour_id, departure_date, return_date, capacity, status, note) VALUES (:i, :t, :d, :r, :c, :s, :n)")
          .param("i", id).param("t", tourId).param("d", r.departureDate()).param("r", r.returnDate()).param("c", capacity).param("s", r.status() == null ? "OPEN" : r.status()).param("n", Text.blankToNull(r.note())).update();
    } else {
      var row = jdbc.sql("SELECT held + confirmed, departure_date IS NULL FROM tour_departures WHERE id = :i AND tour_id = :t FOR UPDATE").param("i", id).param("t", tourId).query((rs, n) -> new Object[] {rs.getInt(1), rs.getBoolean(2)}).optional()
          .orElseThrow(() -> ApiException.notFound("DEPARTURE_NOT_FOUND", "Tarix tapılmadı"));
      int cur = (int) row[0];
      if ((boolean) row[1] != standing) throw ApiException.invalid("departureDate", "DATE_MODE_CHANGE", "Tarixli qeyd tarixsizə (və əksinə) çevrilə bilməz");
      if (capacity < cur) throw ApiException.conflict("CAPACITY_BELOW_BOOKED", "Tutumluluq artıq rezerv edilmiş yerlərdən az ola bilməz (" + cur + ")");
      jdbc.sql("UPDATE tour_departures SET departure_date = :d, return_date = :r, capacity = :c, status = COALESCE(:s, status), note = :n, updated_at = now() WHERE id = :i")
          .param("d", r.departureDate()).param("r", r.returnDate()).param("c", capacity).param("s", r.status()).param("n", Text.blankToNull(r.note())).param("i", id).update();
    }
    jdbc.sql("DELETE FROM departure_prices WHERE departure_id = :d").param("d", id).update();
    for (PriceRow p : r.prices())
      jdbc.sql("INSERT INTO departure_prices (id, departure_id, room_option_id, passenger_type, amount) VALUES (:i, :d, :r, :t, :a)").param("i", Ids.next()).param("d", id).param("r", p.roomOptionId()).param("t", p.passengerType()).param("a", p.amount()).update();
    projection.refresh(tourId);
    audit.log("tour.departure_saved", "TOUR", tourId, companyId, standing ? "tarixsiz" : r.departureDate().toString());
    return editor(companyId, tourId);
  }

  /** Adds many dates at once, all or nothing. Dates the tour already has are skipped, not duplicated. */
  @Transactional
  public BulkDepartureResult addDepartures(UUID companyId, UUID tourId, BulkDepartureRequest r) {
    Tour t = load(companyId, tourId);
    requireEditable(t);
    validatePrices(t, tourId, r.prices());
    LocalDate today = LocalDate.now();
    var unique = new java.util.TreeSet<>(r.dates());
    if (unique.first().isBefore(today)) throw ApiException.invalid("dates", "PAST_DATE", "Keçmiş tarix əlavə etmək olmaz");
    Set<LocalDate> existing = new HashSet<>(jdbc.sql("SELECT departure_date FROM tour_departures WHERE tour_id = :t AND departure_date IS NOT NULL").param("t", tourId).query(LocalDate.class).list());
    List<LocalDate> skipped = new ArrayList<>();
    int created = 0;
    for (LocalDate d : unique) {
      if (existing.contains(d)) { skipped.add(d); continue; }
      UUID id = Ids.next();
      LocalDate ret = r.returnAfterDays() == null || r.returnAfterDays() == 0 ? null : d.plusDays(r.returnAfterDays());
      jdbc.sql("INSERT INTO tour_departures (id, tour_id, departure_date, return_date, capacity, status, note) VALUES (:i, :t, :d, :r, :c, 'OPEN', :n)")
          .param("i", id).param("t", tourId).param("d", d).param("r", ret).param("c", r.capacity()).param("n", Text.blankToNull(r.note())).update();
      for (PriceRow p : r.prices())
        jdbc.sql("INSERT INTO departure_prices (id, departure_id, room_option_id, passenger_type, amount) VALUES (:i, :d, :r, :t, :a)").param("i", Ids.next()).param("d", id).param("r", p.roomOptionId()).param("t", p.passengerType()).param("a", p.amount()).update();
      created++;
    }
    if (created > 0) projection.refresh(tourId);
    audit.log("tour.departures_added", "TOUR", tourId, companyId, created + " tarix");
    return new BulkDepartureResult(created, skipped, editor(companyId, tourId));
  }

  private void validatePrices(Tour t, UUID tourId, List<PriceRow> prices) {
    boolean pkg = "PER_PACKAGE".equals(t.getPriceMode());
    Set<String> keys = new HashSet<>();
    Set<UUID> rooms = new HashSet<>(jdbc.sql("SELECT id FROM room_options WHERE tour_id = :t").param("t", tourId).query(UUID.class).list());
    boolean hasBase = false;
    for (PriceRow p : prices) {
      if (!Set.of("ADULT", "CHILD", "INFANT", "PACKAGE").contains(p.passengerType())) throw ApiException.invalid("prices", "INVALID_PASSENGER_TYPE", "Qiymət növü yanlışdır");
      if (pkg != "PACKAGE".equals(p.passengerType())) throw ApiException.invalid("prices", "PRICE_MODE_MISMATCH", pkg ? "Paket qiymətli turda yalnız PACKAGE qiyməti əlavə olunur" : "Nəfər qiymətli turda ADULT/CHILD/INFANT qiyməti əlavə olunur");
      if (p.roomOptionId() != null && !rooms.contains(p.roomOptionId())) throw ApiException.invalid("prices", "ROOM_NOT_FOUND", "Otaq növü tapılmadı");
      if (!keys.add(p.roomOptionId() + ":" + p.passengerType())) throw ApiException.invalid("prices", "DUPLICATE_PRICE", "Eyni qiymət təkrarlanır");
      if (p.roomOptionId() == null && (p.passengerType().equals("ADULT") || p.passengerType().equals("PACKAGE"))) hasBase = true;
    }
    if (!hasBase && !prices.isEmpty() || prices.isEmpty()) throw ApiException.invalid("prices", "BASE_PRICE_REQUIRED", pkg ? "Paket qiyməti tələb olunur" : "Böyük üçün əsas qiymət tələb olunur");
  }

  @Transactional
  public TourEditorView deleteDeparture(UUID companyId, UUID tourId, UUID departureId) {
    Tour t = load(companyId, tourId);
    requireEditable(t);
    var d = jdbc.sql("SELECT held + confirmed FROM tour_departures WHERE id = :i AND tour_id = :t FOR UPDATE").param("i", departureId).param("t", tourId).query(Integer.class).optional()
        .orElseThrow(() -> ApiException.notFound("DEPARTURE_NOT_FOUND", "Tarix tapılmadı"));
    boolean booked = d > 0 || jdbc.sql("SELECT 1 FROM bookings WHERE departure_id = :d LIMIT 1").param("d", departureId).query(Integer.class).optional().isPresent();
    if (booked) throw ApiException.conflict("DEPARTURE_HAS_BOOKINGS", "Rezervasiyası olan tarix silinə bilməz, bağlayın");
    jdbc.sql("DELETE FROM tour_departures WHERE id = :i").param("i", departureId).update();
    projection.refresh(tourId);
    return editor(companyId, tourId);
  }

  // ---------------- views ----------------
  @Transactional(readOnly = true)
  public TourEditorView editor(UUID companyId, UUID id) {
    Tour t = load(companyId, id);
    TourRequest base = new TourRequest(t.getTitle(), t.getCategoryId(), t.getSummary(), t.getDescription(), t.getCountryId(), t.getCityId(), t.getOriginCityId(), t.getDeparturePoint(),
        t.getDurationDays(), t.getDurationNights(), t.getCurrency(), t.getPriceMode(), t.getDiscountPercent(), t.getHotelName(), t.getHotelStars(), t.getMealPlan(), t.getFlightInfo(),
        t.getBaggageInfo(), t.isTransferIncluded(), t.getTransferInfo(), t.getPaymentTerms(), t.getCancellationTerms(), t.getHotelId(), t.getChildPercent(), t.getInfantPercent());
    List<RoomView> rooms = jdbc.sql("SELECT id, name, capacity, description, stars, hotel_id FROM room_options WHERE tour_id = :t ORDER BY position").param("t", id)
        .query((rs, n) -> new RoomView(rs.getObject(1, UUID.class), rs.getString(2), rs.getInt(3), rs.getString(4), rs.getObject(5, Integer.class), rs.getObject(6, UUID.class))).list();
    List<ItineraryView> itinerary = jdbc.sql("SELECT day_number, title, description, meals FROM itinerary_days WHERE tour_id = :t ORDER BY day_number").param("t", id)
        .query((rs, n) -> new ItineraryView(rs.getInt(1), rs.getString(2), rs.getString(3), rs.getString(4))).list();
    List<String> included = jdbc.sql("SELECT text FROM tour_inclusions WHERE tour_id = :t AND kind = 'INCLUDED' ORDER BY position").param("t", id).query(String.class).list();
    List<String> excluded = jdbc.sql("SELECT text FROM tour_inclusions WHERE tour_id = :t AND kind = 'EXCLUDED' ORDER BY position").param("t", id).query(String.class).list();
    List<MediaView> media = jdbc.sql("SELECT id, file_id, alt, position FROM tour_media WHERE tour_id = :t ORDER BY position").param("t", id)
        .query((rs, n) -> new MediaView(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getInt(4))).list();
    List<DepartureView> departures = departures(id);
    var proj = jdbc.sql("SELECT min_price, seats_available FROM tours WHERE id = :t").param("t", id).query((rs, n) -> new Object[] {rs.getBigDecimal(1), rs.getInt(2)}).single();
    return new TourEditorView(t.getId(), t.getStatus(), t.getStatusReason(), t.getSlug(), base, t.getCoverFileId(), rooms, itinerary, included, excluded, media, departures,
        (java.math.BigDecimal) proj[0], (int) proj[1], t.getUpdatedAt(), t.getPublishedAt());
  }

  List<DepartureView> departures(UUID tourId) {
    record D(UUID id, LocalDate dep, LocalDate ret, int cap, int held, int conf, String status, String note) {}
    List<D> rows = jdbc.sql("SELECT id, departure_date, return_date, capacity, held, confirmed, status, note FROM tour_departures WHERE tour_id = :t ORDER BY departure_date NULLS FIRST").param("t", tourId)
        .query((rs, n) -> new D(rs.getObject(1, UUID.class), rs.getObject(2, LocalDate.class), rs.getObject(3, LocalDate.class), rs.getInt(4), rs.getInt(5), rs.getInt(6), rs.getString(7), rs.getString(8))).list();
    Map<UUID, List<PriceRow>> prices = new HashMap<>();
    jdbc.sql("SELECT p.departure_id, p.room_option_id, p.passenger_type, p.amount FROM departure_prices p JOIN tour_departures d ON d.id = p.departure_id WHERE d.tour_id = :t").param("t", tourId)
        .query((rs, n) -> {
          prices.computeIfAbsent(rs.getObject(1, UUID.class), k -> new ArrayList<>()).add(new PriceRow(rs.getObject(2, UUID.class), rs.getString(3), rs.getBigDecimal(4)));
          return 0;
        }).list();
    return rows.stream().map(d -> new DepartureView(d.id(), d.dep(), d.ret(), d.cap(), d.held(), d.conf(), d.cap() - d.held() - d.conf(), d.status(), d.note(), prices.getOrDefault(d.id(), List.of()))).toList();
  }

  @Transactional(readOnly = true)
  public PageResponse<TourRow> list(UUID companyId, String status, String q, Paging paging, String sort) {
    SqlQuery query = new SqlQuery(
        """
        t.id, t.title, t.slug, t.status, sc.name_az AS category, concat_ws(', ', ci.name_az, co.name_az) AS destination, t.min_price, t.currency, t.seats_available, t.next_departure,
        t.cover_file_id, t.updated_at, (SELECT count(*) FROM bookings b WHERE b.tour_id = t.id) AS bookings
        """,
        "tours t JOIN service_categories sc ON sc.id = t.category_id LEFT JOIN cities ci ON ci.id = t.city_id LEFT JOIN countries co ON co.id = t.country_id")
        .where("t.company_id = :c", "c", companyId);
    query.whereIf(status, "t.status = :status", "status");
    if (q != null && !q.isBlank()) query.where("t.search_text LIKE :q", "q", "%" + Text.fold(q) + "%");
    String order = Sorts.order(sort, Map.of("title", "t.title", "updatedAt", "t.updated_at", "price", "t.min_price", "departure", "t.next_departure", "status", "t.status"), "t.updated_at DESC", "t.id");
    return query.page(jdbc, paging, order, (rs, n) -> new TourRow(rs.getObject("id", UUID.class), rs.getString("title"), rs.getString("slug"), rs.getString("status"), rs.getString("category"),
        rs.getString("destination"), rs.getBigDecimal("min_price"), rs.getString("currency"), rs.getInt("seats_available"), rs.getObject("next_departure", LocalDate.class),
        rs.getObject("cover_file_id", UUID.class), rs.getTimestamp("updated_at").toInstant(), rs.getLong("bookings")));
  }

  /** Counts per status for the tab bar, plus open seats on live listings and total bookings. */
  @Transactional(readOnly = true)
  public TourStats stats(UUID companyId) {
    Map<String, Long> byStatus = new LinkedHashMap<>();
    jdbc.sql("SELECT status, count(*) FROM tours WHERE company_id = :c GROUP BY status").param("c", companyId).query((rs, n) -> { byStatus.put(rs.getString(1), rs.getLong(2)); return 0; }).list();
    long total = byStatus.values().stream().mapToLong(Long::longValue).sum();
    long seats = jdbc.sql("SELECT COALESCE(sum(seats_available), 0) FROM tours WHERE company_id = :c AND status = 'PUBLISHED'").param("c", companyId).query(Long.class).single();
    long bookings = jdbc.sql("SELECT count(*) FROM bookings WHERE company_id = :c AND tour_id IS NOT NULL").param("c", companyId).query(Long.class).single();
    return new TourStats(byStatus, total, seats, bookings);
  }

  // ---------------- lifecycle ----------------
  @Transactional
  public TourEditorView submit(UUID companyId, UUID id) {
    Tour t = load(companyId, id);
    if (!Set.of("DRAFT", "REVISION_REQUIRED", "REJECTED", "PAUSED", "EXPIRED").contains(t.getStatus()))
      throw ApiException.conflict("INVALID_STATUS", "Tur bu statusda moderasiyaya göndərilə bilməz");
    Map<String, String> missing = completeness(t);
    if (!missing.isEmpty()) throw new ApiException(org.springframework.http.HttpStatus.UNPROCESSABLE_ENTITY, "TOUR_INCOMPLETE", "Tur məlumatları tam deyil", missing);
    t.setStatus("PENDING_REVIEW");
    t.setSubmittedAt(Instant.now());
    t.setStatusReason(null);
    tours.saveAndFlush(t);
    jdbc.sql("UPDATE moderation_requests SET status = 'CANCELLED' WHERE target_id = :t AND status = 'PENDING'").param("t", id).update();
    jdbc.sql("INSERT INTO moderation_requests (id, target_type, target_id, company_id, resubmission, submitted_by) VALUES (:i, 'TOUR', :t, :c, :r, :u)")
        .param("i", Ids.next()).param("t", id).param("c", companyId).param("r", t.getPublishedAt() != null).param("u", CurrentUser.userId()).update();
    notifications.toAdmins("platform.listings.moderate", "tour.submitted", "Yeni elan yoxlama gözləyir", t.getTitle(), "/moderation");
    audit.log("tour.submitted", "TOUR", id, companyId, t.getTitle());
    if (props.getDev().isAutoApprove()) {
      autoApprove(t);
      tours.saveAndFlush(t);
      projection.refresh(id);
    }
    return editor(companyId, id);
  }

  private Map<String, String> completeness(Tour t) {
    Map<String, String> m = new LinkedHashMap<>();
    if (t.getDescription() == null || t.getDescription().length() < 50) m.put("description", "Təsvir ən azı 50 simvol olmalıdır");
    if (t.getCountryId() == null) m.put("countryId", "Ölkə seçilməlidir");
    if (t.getCityId() == null) m.put("cityId", "Şəhər seçilməlidir");
    if (t.getDurationDays() == null) m.put("durationDays", "Müddət göstərilməlidir");
    if (t.getCancellationTerms() == null) m.put("cancellationTerms", "Ləğv şərtləri tələb olunur");
    if (t.getPaymentTerms() == null) m.put("paymentTerms", "Ödəniş şərtləri tələb olunur");
    long media = jdbc.sql("SELECT count(*) FROM tour_media WHERE tour_id = :t").param("t", t.getId()).query(Long.class).single();
    if (media == 0) m.put("media", "Ən azı bir şəkil əlavə edin");
    long deps = jdbc.sql("SELECT count(*) FROM tour_departures d WHERE d.tour_id = :t AND d.status = 'OPEN' AND (d.departure_date IS NULL OR (d.departure_date >= current_date AND d.capacity > d.held + d.confirmed)) AND EXISTS (SELECT 1 FROM departure_prices p WHERE p.departure_id = d.id AND p.room_option_id IS NULL AND p.passenger_type = :type)")
        .param("t", t.getId()).param("type", "PER_PACKAGE".equals(t.getPriceMode()) ? "PACKAGE" : "ADULT").query(Long.class).single();
    if (deps == 0) m.put("departures", "Qiymətli və boş yerli ən azı bir gələcək tarix əlavə edin və ya tarixsiz qiymət göstərin");
    if (jdbc.sql("SELECT count(*) FROM itinerary_days WHERE tour_id = :t").param("t", t.getId()).query(Long.class).single() == 0)
      m.put("itinerary", "Gün-gün proqram əlavə edin");
    return m;
  }

  @Transactional
  public TourEditorView withdraw(UUID companyId, UUID id) {
    Tour t = load(companyId, id);
    if (!"PENDING_REVIEW".equals(t.getStatus())) throw ApiException.conflict("INVALID_STATUS", "Yalnız yoxlamada olan tur geri çəkilə bilər");
    boolean wasLive = t.getPreviousStatus() != null && LIVE.contains(t.getPreviousStatus());
    t.setStatus(wasLive ? t.getPreviousStatus() : "DRAFT");
    t.setPreviousStatus(null);
    tours.saveAndFlush(t);
    jdbc.sql("UPDATE moderation_requests SET status = 'CANCELLED' WHERE target_id = :t AND status = 'PENDING'").param("t", id).update();
    projection.refresh(id);
    audit.log("tour.withdrawn", "TOUR", id, companyId, null);
    return editor(companyId, id);
  }

  @Transactional
  public TourEditorView pause(UUID companyId, UUID id) {
    Tour t = load(companyId, id);
    if (!LIVE.contains(t.getStatus())) throw ApiException.conflict("INVALID_STATUS", "Yalnız yayımda olan tur dayandırıla bilər");
    t.setStatus("PAUSED");
    tours.saveAndFlush(t);
    audit.log("tour.paused", "TOUR", id, companyId, null);
    return editor(companyId, id);
  }

  @Transactional
  public TourEditorView resume(UUID companyId, UUID id) {
    Tour t = load(companyId, id);
    if (!"PAUSED".equals(t.getStatus())) throw ApiException.conflict("INVALID_STATUS", "Tur dayandırılmayıb");
    if (t.isUnreviewedChanges()) return submit(companyId, id);
    t.setStatus("PUBLISHED");
    tours.saveAndFlush(t);
    projection.refresh(id);
    audit.log("tour.resumed", "TOUR", id, companyId, null);
    return editor(companyId, id);
  }

  @Transactional
  public TourEditorView archive(UUID companyId, UUID id) {
    Tour t = load(companyId, id);
    if ("ARCHIVED".equals(t.getStatus())) return editor(companyId, id);
    long active = jdbc.sql("SELECT count(*) FROM bookings WHERE tour_id = :t AND status IN ('NEW','PENDING_CONFIRMATION','CONFIRMED','IN_PROGRESS')").param("t", id).query(Long.class).single();
    if (active > 0) throw ApiException.conflict("ACTIVE_BOOKINGS", "Aktiv rezervasiyası olan tur arxivlənə bilməz");
    jdbc.sql("UPDATE moderation_requests SET status = 'CANCELLED' WHERE target_id = :t AND status = 'PENDING'").param("t", id).update();
    t.setPreviousStatus(t.getStatus());
    t.setStatus("ARCHIVED");
    tours.saveAndFlush(t);
    audit.log("tour.archived", "TOUR", id, companyId, null);
    return editor(companyId, id);
  }

  @Transactional
  public TourEditorView unarchive(UUID companyId, UUID id) {
    Tour t = load(companyId, id);
    if (!"ARCHIVED".equals(t.getStatus())) throw ApiException.conflict("INVALID_STATUS", "Tur arxivdə deyil");
    t.setStatus("DRAFT");
    t.setUnreviewedChanges(true);
    tours.saveAndFlush(t);
    return editor(companyId, id);
  }

  @Transactional
  public TourEditorView duplicate(UUID companyId, UUID id) {
    Tour src = load(companyId, id);
    Tour t = new Tour();
    t.setCompanyId(companyId);
    t.setStatus("DRAFT");
    t.setSlug(uniqueSlug(src.getTitle()));
    t.setCreatedBy(CurrentUser.userId());
    t.setTitle(src.getTitle() + " (kopya)");
    t.setCategoryId(src.getCategoryId()); t.setSummary(src.getSummary()); t.setDescription(src.getDescription()); t.setCountryId(src.getCountryId()); t.setCityId(src.getCityId());
    t.setOriginCityId(src.getOriginCityId()); t.setDeparturePoint(src.getDeparturePoint()); t.setDurationDays(src.getDurationDays()); t.setDurationNights(src.getDurationNights());
    t.setCurrency(src.getCurrency()); t.setPriceMode(src.getPriceMode()); t.setDiscountPercent(src.getDiscountPercent()); t.setHotelName(src.getHotelName()); t.setHotelStars(src.getHotelStars()); t.setHotelId(src.getHotelId());
    t.setChildPercent(src.getChildPercent()); t.setInfantPercent(src.getInfantPercent());
    t.setMealPlan(src.getMealPlan()); t.setFlightInfo(src.getFlightInfo()); t.setBaggageInfo(src.getBaggageInfo()); t.setTransferIncluded(src.isTransferIncluded()); t.setTransferInfo(src.getTransferInfo());
    t.setPaymentTerms(src.getPaymentTerms()); t.setCancellationTerms(src.getCancellationTerms()); t.setCoverFileId(src.getCoverFileId());
    tours.saveAndFlush(t);
    UUID nid = t.getId();
    jdbc.sql("INSERT INTO itinerary_days (id, tour_id, day_number, title, description, meals) SELECT gen_random_uuid(), :n, day_number, title, description, meals FROM itinerary_days WHERE tour_id = :o").param("n", nid).param("o", id).update();
    jdbc.sql("INSERT INTO tour_inclusions (id, tour_id, kind, text, position) SELECT gen_random_uuid(), :n, kind, text, position FROM tour_inclusions WHERE tour_id = :o").param("n", nid).param("o", id).update();
    jdbc.sql("INSERT INTO tour_media (id, tour_id, file_id, alt, position) SELECT gen_random_uuid(), :n, file_id, alt, position FROM tour_media WHERE tour_id = :o").param("n", nid).param("o", id).update();
    jdbc.sql("INSERT INTO room_options (id, tour_id, name, capacity, description, stars, hotel_id, position) SELECT gen_random_uuid(), :n, name, capacity, description, stars, hotel_id, position FROM room_options WHERE tour_id = :o").param("n", nid).param("o", id).update();
    projection.refresh(nid);
    projection.refreshSearchText(nid);
    audit.log("tour.duplicated", "TOUR", nid, companyId, id.toString());
    return editor(companyId, nid);
  }

  // ---------------- admin moderation ----------------
  @Transactional(readOnly = true)
  public PageResponse<ModerationRow> moderationQueue(String status, String q, Paging paging) {
    SqlQuery query = new SqlQuery("m.id, m.target_id, t.title, m.company_id, c.brand_name, m.status, m.resubmission, m.submitted_at, m.reviewed_at, m.reason",
        "moderation_requests m JOIN tours t ON t.id = m.target_id JOIN companies c ON c.id = m.company_id");
    query.where("m.status = :s", "s", status == null || status.isBlank() ? "PENDING" : status);
    if (q != null && !q.isBlank()) query.where("(lower(t.title) LIKE :q OR lower(c.brand_name) LIKE :q)", "q", "%" + q.trim().toLowerCase() + "%");
    return query.page(jdbc, paging, "m.submitted_at ASC, m.id", (rs, n) -> new ModerationRow(rs.getObject("id", UUID.class), rs.getObject("target_id", UUID.class), rs.getString("title"),
        rs.getObject("company_id", UUID.class), rs.getString("brand_name"), rs.getString("status"), rs.getBoolean("resubmission"), rs.getTimestamp("submitted_at").toInstant(),
        rs.getTimestamp("reviewed_at") == null ? null : rs.getTimestamp("reviewed_at").toInstant(), rs.getString("reason")));
  }

  @Transactional
  public ModerationRow moderate(UUID requestId, String decision, String reason) {
    var req = jdbc.sql("SELECT target_id, company_id, status FROM moderation_requests WHERE id = :i FOR UPDATE").param("i", requestId)
        .query((rs, n) -> new Object[] {rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3)}).optional()
        .orElseThrow(() -> ApiException.notFound("MODERATION_NOT_FOUND", "Sorğu tapılmadı"));
    if (!"PENDING".equals(req[2])) throw ApiException.conflict("ALREADY_DECIDED", "Bu sorğu artıq qərara bağlanıb");
    UUID tourId = (UUID) req[0];
    UUID companyId = (UUID) req[1];
    Tour t = tours.findById(tourId).orElseThrow(() -> ApiException.notFound("TOUR_NOT_FOUND", "Tur tapılmadı"));
    String newReq;
    String newTour;
    switch (decision) {
      case "APPROVE" -> { newReq = "APPROVED"; newTour = "PUBLISHED"; }
      case "REQUEST_REVISION" -> { newReq = "REVISION_REQUIRED"; newTour = "REVISION_REQUIRED"; }
      case "REJECT" -> { newReq = "REJECTED"; newTour = "REJECTED"; }
      default -> throw ApiException.invalid("decision", "INVALID_DECISION", "Qərar yanlışdır");
    }
    if (!"APPROVE".equals(decision) && (reason == null || reason.isBlank())) throw ApiException.invalid("reason", "REASON_REQUIRED", "Səbəb qeyd olunmalıdır");
    if (!"PENDING_REVIEW".equals(t.getStatus())) throw ApiException.conflict("INVALID_STATUS", "Tur artıq yoxlamada deyil");
    t.setStatus(newTour);
    t.setStatusReason("APPROVE".equals(decision) ? null : reason);
    t.setPreviousStatus(null);
    if ("APPROVE".equals(decision)) {
      t.setUnreviewedChanges(false);
      if (t.getPublishedAt() == null) t.setPublishedAt(Instant.now());
    }
    tours.saveAndFlush(t);
    jdbc.sql("UPDATE moderation_requests SET status = :s, reviewed_by = :u, reviewed_at = now(), reason = :r WHERE id = :i").param("s", newReq).param("u", CurrentUser.userId()).param("r", reason).param("i", requestId).update();
    if ("APPROVE".equals(decision)) projection.refresh(tourId);
    String title = switch (decision) { case "APPROVE" -> "Elanınız təsdiqləndi"; case "REJECT" -> "Elan rədd edildi"; default -> "Elan üçün düzəliş tələb olunur"; };
    notifications.toCompanyWithEmail(companyId, "services.view", "tour." + newTour.toLowerCase(), title, t.getTitle() + (reason == null ? "" : ": " + reason), props.getUrls().getBusiness() + "/services/" + tourId);
    audit.log("tour.moderated", "TOUR", tourId, companyId, decision + (reason == null ? "" : ": " + reason));
    return moderationQueue(newReq, null, Paging.of(1, 100)).items().stream().filter(x -> x.id().equals(requestId)).findFirst().orElseThrow();
  }

  /** Admin can pull a live listing at any time; the company sees the reason. */
  @Transactional
  public void adminTakeDown(UUID tourId, String reason) {
    if (reason == null || reason.isBlank()) throw ApiException.invalid("reason", "REASON_REQUIRED", "Səbəb qeyd olunmalıdır");
    Tour t = tours.findById(tourId).orElseThrow(() -> ApiException.notFound("TOUR_NOT_FOUND", "Tur tapılmadı"));
    if (!LIVE.contains(t.getStatus())) throw ApiException.conflict("INVALID_STATUS", "Yalnız yayımdakı elan dayandırıla bilər");
    t.setStatus("PAUSED");
    t.setStatusReason(reason);
    tours.saveAndFlush(t);
    notifications.toCompanyWithEmail(t.getCompanyId(), "services.view", "tour.taken_down", "Elan yayımdan çıxarıldı", t.getTitle() + ": " + reason, null);
    audit.log("tour.taken_down", "TOUR", tourId, t.getCompanyId(), reason);
  }
}
