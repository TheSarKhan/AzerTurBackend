package online.aztrip.booking;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

public final class BookingDtos {
  private BookingDtos() {}

  public record Contact(@NotBlank @Size(max = 160) String name, @NotBlank @Size(max = 32) String phone, @Email @Size(max = 254) String email) {}

  public record TravelerInput(
      @NotBlank @Size(max = 160) String fullName, String passengerType, LocalDate birthDate, @Size(max = 8) String gender, @Size(max = 60) String citizenship,
      @Size(max = 40) String passportNumber, LocalDate passportExpiry, boolean lead) {}

  /** Marketplace booking request: a customer asks the company to confirm. No payment is taken. */
  public record CreateBookingRequest(
      @NotNull UUID tourId, @NotNull UUID departureId, UUID roomOptionId, @Min(0) @Max(50) int adults, @Min(0) @Max(50) int children, @Min(0) @Max(50) int infants, @Min(1) @Max(50) Integer packages,
      @NotNull @Valid Contact contact, @Valid List<TravelerInput> travelers, @Size(max = 2000) String note, @AssertTrue(message = "Şərtlərlə razılaşmaq tələb olunur") boolean acceptTerms,
      /** For a dateless service: the day the customer would like. Ignored for a dated departure. */
      LocalDate preferredDate,
      /** For a dateless service: the day the customer would like to come back. */
      LocalDate preferredEndDate) {}

  public record CompanyContact(String name, String phone, String email) {}

  public record BookingConfirmation(
      String code, String status, String serviceTitle, LocalDate serviceDate, String currency, BigDecimal total, Instant holdExpiresAt, CompanyContact company, String message) {}

  public record ItemInput(@NotBlank @Size(max = 250) String description, @Min(1) @Max(1000) int quantity, @NotNull @DecimalMin("0") BigDecimal unitPrice) {}

  public record ManualBookingRequest(
      @NotBlank String source, UUID customerId, @Valid Contact contact, UUID tourId, UUID departureId, UUID roomOptionId, @Min(0) @Max(50) int adults, @Min(0) @Max(50) int children,
      @Min(0) @Max(50) int infants, @Min(1) @Max(50) Integer packages, @Size(max = 250) String serviceTitle, LocalDate serviceDate, LocalDate serviceEndDate, @Size(min = 3, max = 3) String currency,
      @Valid List<ItemInput> items, @DecimalMin("0") BigDecimal discount, String initialStatus, @Size(max = 2000) String customerNote, @Size(max = 4000) String internalNote,
      UUID assignedMemberId, UUID leadId, UUID quotationId, @Valid List<TravelerInput> travelers) {}

  public record UpdateBookingRequest(@Size(max = 2000) String customerNote, @Size(max = 4000) String internalNote, UUID assignedMemberId, @Size(max = 160) String contactName, @Size(max = 32) String contactPhone,
      @Email @Size(max = 254) String contactEmail) {}

  public record ActionRequest(@NotBlank String action, @Size(max = 1000) String reason) {}

  public record PaymentRequest(@NotNull @DecimalMin("0.01") BigDecimal amount, @NotBlank String method, Instant paidAt, @Size(max = 120) String reference, @Size(max = 500) String note) {}

  public record VoidRequest(@NotBlank @Size(max = 300) String reason) {}

  public record RefundRequest(@NotNull @DecimalMin("0.01") BigDecimal amount, @NotBlank @Size(max = 500) String reason) {}

  public record CompleteRefundRequest(@NotBlank String method, Instant refundedAt) {}

  public record NoteRequest(@NotBlank @Size(max = 4000) String body) {}

  public record DocumentRequest(@NotNull UUID fileId, String kind, @Size(max = 300) String note) {}

  public record TrackRequest(@NotBlank @Size(max = 20) String code, @NotBlank @Size(max = 254) String contact) {}

  public record CancelRequest(@NotBlank @Size(max = 20) String code, @NotBlank @Size(max = 254) String contact, @Size(max = 1000) String reason) {}

  // ---- views ----
  public record BookingRow(
      UUID id, String code, String serviceTitle, UUID customerId, String customerName, String customerPhone, String status, String paymentStatus, String source, String currency, BigDecimal total,
      BigDecimal paid, LocalDate serviceDate, Instant createdAt, String assignedName, Instant holdExpiresAt, boolean cancellationRequested) {}

  public record ItemView(String kind, String description, int quantity, BigDecimal unitPrice, BigDecimal total) {}

  public record TravelerView(UUID id, String fullName, String passengerType, LocalDate birthDate, String gender, String citizenship, String passportMasked, LocalDate passportExpiry, boolean lead) {}

  public record EventView(UUID id, String kind, String fromStatus, String toStatus, String body, String actorLabel, Instant createdAt) {}

  public record PaymentView(UUID id, BigDecimal amount, String currency, String method, Instant paidAt, String reference, String note, String recordedBy, boolean voided, String voidReason) {}

  public record RefundView(UUID id, BigDecimal amount, String currency, String status, String method, String reason, Instant refundedAt, Instant createdAt) {}

  public record DocumentView(UUID id, UUID fileId, String fileName, String kind, String note, Instant createdAt) {}

  public record CommissionView(BigDecimal percent, BigDecimal amount, String status) {}

  public record BookingDetail(
      UUID id, String code, String source, String status, String paymentStatus, UUID customerId, String customerName, String contactName, String contactPhone, String contactEmail, UUID tourId,
      UUID departureId, UUID roomOptionId, String serviceTitle, LocalDate serviceDate, LocalDate serviceEndDate, String currency, int adults, int children, int infants, int seats, BigDecimal subtotal,
      BigDecimal discount, BigDecimal total, BigDecimal paid, BigDecimal refunded, BigDecimal outstanding, String customerNote, String internalNote, Instant holdExpiresAt, UUID assignedMemberId,
      String assignedName, String cancelReason, UUID leadId, UUID quotationId, UUID travelRequestId, Instant confirmedAt, Instant completedAt, Instant cancelledAt, Instant createdAt, long version,
      List<ItemView> items, List<TravelerView> travelers, List<EventView> events, List<PaymentView> payments, List<RefundView> refunds, List<DocumentView> documents, CommissionView commission,
      List<String> actions, boolean cancellationRequested) {}

  public record TrackingView(
      String code, String status, String paymentStatus, String serviceTitle, LocalDate serviceDate, LocalDate serviceEndDate, String currency, BigDecimal total, BigDecimal paid, BigDecimal outstanding,
      int adults, int children, int infants, Instant holdExpiresAt, Instant createdAt, CompanyContact company, List<EventView> timeline, boolean cancellationRequested, List<PaymentView> payments,
      List<ItemView> items, String message, String reason) {}

  public record CustomerBookingRow(UUID id, String code, String serviceTitle, String status, String paymentStatus, String currency, BigDecimal total, LocalDate serviceDate, String companyName, UUID tourId, Instant createdAt) {}

  public record ClaimRequest(@NotBlank String code, @NotBlank String contact) {}
}
