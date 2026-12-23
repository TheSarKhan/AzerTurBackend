package online.aztrip.catalog;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

public final class CatalogDtos {
  private CatalogDtos() {}

  // ---- business editing ----
  public record TourRequest(
      @NotBlank @Size(max = 200) String title,
      @NotNull UUID categoryId,
      @Size(max = 500) String summary,
      @Size(max = 20000) String description,
      UUID countryId,
      UUID cityId,
      UUID originCityId,
      @Size(max = 200) String departurePoint,
      @Min(1) @Max(90) Integer durationDays,
      @Min(0) @Max(90) Integer durationNights,
      @NotBlank @Size(min = 3, max = 3) String currency,
      String priceMode,
      @DecimalMin("0") @DecimalMax("99.99") BigDecimal discountPercent,
      @Size(max = 160) String hotelName,
      @Min(1) @Max(5) Integer hotelStars,
      String mealPlan,
      @Size(max = 4000) String flightInfo,
      @Size(max = 4000) String baggageInfo,
      boolean transferIncluded,
      @Size(max = 4000) String transferInfo,
      @Size(max = 4000) String paymentTerms,
      @Size(max = 4000) String cancellationTerms,
      UUID hotelId,
      @Min(0) @Max(100) Integer childPercent,
      @Min(0) @Max(100) Integer infantPercent) {}

  public record RoomRequest(UUID id, @NotBlank @Size(max = 120) String name, @Min(1) @Max(20) int capacity, @Size(max = 300) String description, @Min(1) @Max(5) Integer stars, UUID hotelId) {}

  public record ItineraryRequest(@Min(1) @Max(90) int dayNumber, @NotBlank @Size(max = 200) String title, @Size(max = 5000) String description, @Size(max = 60) String meals) {}

  public record InclusionsRequest(@NotNull List<@NotBlank @Size(max = 300) String> included, @NotNull List<@NotBlank @Size(max = 300) String> excluded) {}

  public record MediaRequest(@NotNull UUID fileId, @Size(max = 200) String alt) {}

  public record PriceRow(UUID roomOptionId, @NotBlank String passengerType, @NotNull @DecimalMin("0") BigDecimal amount) {}

  /** A null departureDate is the tour's standing (dateless) departure: prices only, customers pick a preferred date themselves. */
  public record DepartureRequest(
      LocalDate departureDate, LocalDate returnDate, @Min(0) @Max(10000) int capacity, String status, @Size(max = 300) String note, @NotNull @Valid List<PriceRow> prices) {}

  /** The same capacity, prices and note for many dates; `returnAfterDays` (e.g. duration - 1) derives each return date. */
  public record BulkDepartureRequest(
      @NotNull @Size(min = 1, max = 200) List<LocalDate> dates, @Min(0) @Max(365) Integer returnAfterDays, @Min(0) @Max(10000) int capacity, @Size(max = 300) String note, @NotNull @Valid List<PriceRow> prices) {}

  public record BulkDepartureResult(int created, List<LocalDate> skipped, TourEditorView tour) {}

  public record DepartureView(UUID id, LocalDate departureDate, LocalDate returnDate, int capacity, int held, int confirmed, int available, String status, String note, List<PriceRow> prices) {}

  public record RoomView(UUID id, String name, int capacity, String description, Integer stars, UUID hotelId) {}

  public record ItineraryView(int dayNumber, String title, String description, String meals) {}

  public record MediaView(UUID id, UUID fileId, String alt, int position) {}

  public record TourEditorView(
      UUID id, String status, String statusReason, String slug, TourRequest base, UUID coverFileId, List<RoomView> rooms, List<ItineraryView> itinerary,
      List<String> included, List<String> excluded, List<MediaView> media, List<DepartureView> departures, BigDecimal minPrice, int seatsAvailable, Instant updatedAt, Instant publishedAt) {}

  public record TourRow(UUID id, String title, String slug, String status, String category, String destination, BigDecimal minPrice, String currency, int seatsAvailable,
      LocalDate nextDeparture, UUID coverFileId, Instant updatedAt, long bookings) {}

  public record TourStats(java.util.Map<String, Long> byStatus, long total, long openSeats, long bookings) {}

  public record ReasonRequest(@Size(max = 2000) String reason) {}

  // ---- public ----
  public record TourCard(
      UUID id, String slug, String title, String category, String country, String city, Integer durationDays, Integer durationNights, String hotelName, Integer hotelStars, String mealPlan,
      String companyName, String companySlug, UUID companyLogoFileId, BigDecimal price, BigDecimal oldPrice, String currency, String priceUnit, int discountPercent, LocalDate nextDeparture,
      int seatsAvailable, UUID coverFileId, boolean sponsored, boolean transferIncluded) {}

  public record SearchParams(
      String q, UUID categoryId, String categoryCode, UUID countryId, UUID cityId, UUID companyId, LocalDate dateFrom, LocalDate dateTo, Integer travelers, BigDecimal budgetMin,
      BigDecimal budgetMax, Integer minStars, List<String> meals, Integer durationMin, Integer durationMax, Boolean discount, String sort, Integer page, Integer size) {}

  public record PublicDeparture(UUID id, LocalDate departureDate, LocalDate returnDate, int available, List<PriceRow> prices) {}

  public record CompanyMini(UUID id, String name, String slug, UUID logoFileId, boolean verified) {}

  public record TourDetail(
      UUID id, String slug, String title, String summary, String description, String category, String categoryCode, UUID countryId, String country, UUID cityId, String city, String origin,
      String departurePoint, Integer durationDays, Integer durationNights, String currency, String priceMode, int discountPercent, String hotelName, Integer hotelStars, String mealPlan,
      String flightInfo, String baggageInfo, boolean transferIncluded, String transferInfo, String paymentTerms, String cancellationTerms, String status, BigDecimal price, BigDecimal oldPrice,
      int seatsAvailable, UUID coverFileId, List<MediaView> media, List<RoomView> rooms, List<ItineraryView> itinerary, List<String> included, List<String> excluded,
      List<PublicDeparture> departures, CompanyMini company, boolean sponsored, BigDecimal latitude, BigDecimal longitude,
      List<online.aztrip.hotel.HotelService.HotelView> hotels) {}

  public record QuoteRequest(@NotNull UUID departureId, UUID roomOptionId, @Min(0) @Max(50) int adults, @Min(0) @Max(50) int children, @Min(0) @Max(50) int infants, @Min(1) @Max(50) Integer packages) {}

  public record QuoteLine(String kind, String description, int quantity, BigDecimal unitPrice, BigDecimal total) {}

  public record Quote(String currency, List<QuoteLine> lines, BigDecimal subtotal, BigDecimal discountPercent, BigDecimal discount, BigDecimal total, int seats, int available) {}

  public record DestinationCard(UUID id, String slug, String name, String country, UUID countryId, long tours, BigDecimal fromPriceAzn, BigDecimal latitude, BigDecimal longitude) {}

  public record DestinationDetail(DestinationCard destination, List<TourCard> tours) {}

  public record HomeData(List<TourCard> featured, List<TourCard> domestic, List<TourCard> international, List<DestinationCard> destinations, List<BannerView> banners) {}

  public record BannerView(UUID id, String title, String subtitle, UUID imageFileId, String linkUrl, String placement, boolean sponsored) {}

  // ---- moderation ----
  public record ModerationRow(UUID id, UUID tourId, String tourTitle, UUID companyId, String companyName, String status, boolean resubmission, Instant submittedAt, Instant reviewedAt, String reason) {}

  public record ModerationDecision(@NotBlank String decision, @Size(max = 2000) String reason) {}
}
