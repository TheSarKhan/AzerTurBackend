package online.aztrip.request;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

public final class RequestDtos {
  private RequestDtos() {}

  public record CreateRequest(
      @NotNull UUID categoryId, UUID destinationCountryId, UUID destinationCityId, @Size(max = 200) String destinationText, UUID originCityId, @Size(max = 200) String originText, LocalDate dateFrom, LocalDate dateTo,
      @Min(0) @Max(60) Integer flexibleDays, @Min(1) @Max(50) int adults, @Min(0) @Max(50) int children, @Min(0) @Max(50) int infants, @DecimalMin("0") BigDecimal budgetMin, @DecimalMin("0") BigDecimal budgetMax,
      @Size(min = 3, max = 3) String currency, @Min(1) @Max(5) Integer hotelStarsMin, @Size(max = 8) String mealPlan, @Size(max = 2000) String extras, @Size(max = 4000) String notes,
      @NotBlank @Size(max = 160) String contactName, @NotBlank @Size(max = 32) String contactPhone, @Email @Size(max = 254) String contactEmail, @AssertTrue(message = "Razılıq tələb olunur") boolean consentShare) {}

  public record Created(String code, String status, String accessToken, String trackUrl, int companiesNotified) {}

  public record OfferRequest(
      @NotBlank @Size(max = 200) String title, @Size(max = 5000) String description, @NotNull @DecimalMin("0") @DecimalMax(value = "1000000", message = "Qiymət 1 000 000-dan çox ola bilməz") BigDecimal price, @NotBlank @Size(min = 3, max = 3) String currency, @Size(max = 160) String hotelName,
      @Min(0) @Max(90) Integer nights, @Size(max = 4000) String inclusions, LocalDate validUntil, UUID tourId) {}

  public record OfferView(UUID id, UUID companyId, String companyName, String companySlug, UUID companyLogoFileId, String title, String description, BigDecimal price, String currency, String hotelName, Integer nights,
      String inclusions, LocalDate validUntil, String status, Instant createdAt) {}

  public record RequestSummary(
      UUID id, String code, String category, String destination, String origin, LocalDate dateFrom, LocalDate dateTo, int flexibleDays, int adults, int children, int infants, BigDecimal budgetMin, BigDecimal budgetMax,
      String currency, Integer hotelStarsMin, String mealPlan, String extras, String notes, String status, Instant expiresAt, Instant createdAt) {}

  /** Seen by the requester (guest link or account). */
  public record RequesterView(RequestSummary request, String contactName, String contactPhone, String contactEmail, List<OfferView> offers, UUID selectedOfferId, UUID bookingId) {}

  /** Seen by an assigned company: anonymised until the requester picks that company. */
  public record CompanyRequestView(RequestSummary request, String assignmentStatus, OfferView myOffer, String contactName, String contactPhone, String contactEmail, boolean contactShared) {}

  public record CompanyRequestRow(UUID id, String code, String category, String destination, LocalDate dateFrom, int travelers, BigDecimal budgetMax, String currency, String requestStatus, String assignmentStatus,
      String offerStatus, Instant createdAt, Instant expiresAt) {}

  public record SelectResult(String bookingCode, String status) {}

  public record AdminRequestRow(UUID id, String code, String category, String destination, String contactName, String status, long offers, long companies, Instant createdAt) {}

  public record MyRequestRow(UUID id, String code, String category, String destination, String status, long offers, Instant createdAt) {}
}
