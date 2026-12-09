package online.aztrip.quotation;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

public final class QuotationDtos {
  private QuotationDtos() {}

  public record ItemRequest(@NotBlank @Size(max = 250) String description, @Min(1) @Max(1000) int quantity, @NotNull @DecimalMin("0") BigDecimal unitPrice) {}

  public record OptionRequest(
      @NotBlank @Size(max = 200) String title, @Size(max = 5000) String description, @Size(max = 80) String duration, UUID tourId, LocalDate startDate, LocalDate endDate,
      @Min(1) @Max(500) Integer travelers, boolean recommended, @Size(max = 30) List<@NotBlank @Size(max = 120) String> inclusions, @NotEmpty @Valid List<ItemRequest> items) {}

  public record QuotationRequest(
      @NotBlank @Size(max = 200) String title, UUID customerId, UUID leadId, @NotBlank @Size(min = 3, max = 3) String currency, @Size(max = 5000) String notes, @Size(max = 5000) String terms,
      LocalDate validUntil, @NotEmpty @Size(max = 6) @Valid List<OptionRequest> options) {}

  public record ItemView(String description, int quantity, BigDecimal unitPrice, BigDecimal total) {}

  public record OptionView(UUID id, String title, String description, String duration, UUID tourId, LocalDate startDate, LocalDate endDate, Integer travelers, boolean recommended, BigDecimal total, List<String> inclusions, List<ItemView> items) {}

  public record BankView(String bankName, String accountHolder, String iban, String currency) {}

  public record Brand(String name, String legalName, String voen, UUID logoFileId, String phone, String email, String address, String website, List<BankView> bankAccounts) {}

  public record QuotationView(
      UUID id, String code, String title, String status, UUID customerId, String customerName, String customerPhone, String customerEmail, UUID leadId, String currency, String notes, String terms,
      LocalDate validUntil, Instant sentAt, Instant viewedAt, Instant decidedAt, String decisionNote, UUID selectedOptionId, UUID bookingId, Instant createdAt, List<OptionView> options, Brand brand, String shareUrl) {}

  public record QuotationRow(UUID id, String code, String title, String status, UUID customerId, String customerName, String currency, BigDecimal minTotal, BigDecimal maxTotal, LocalDate validUntil, Instant createdAt, Instant sentAt) {}

  public record SendResult(QuotationView quotation, String shareUrl) {}

  public record DecisionRequest(UUID optionId, @Size(max = 1000) String note) {}

  public record ConvertRequest(String initialStatus, UUID assignedMemberId) {}

  /** What the customer sees on the public offer page: no internal ids beyond the option, no other customers. */
  public record PublicOffer(String code, String title, String status, String currency, String notes, String terms, LocalDate validUntil, boolean expired, boolean decided, UUID selectedOptionId,
      String customerName, List<OptionView> options, Brand brand) {}
}
