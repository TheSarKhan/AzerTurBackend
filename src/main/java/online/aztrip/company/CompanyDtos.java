package online.aztrip.company;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class CompanyDtos {
  private CompanyDtos() {}

  public record PartnerRegistrationRequest(
      @NotBlank @Email @Size(max = 254) String email,
      @NotBlank @Size(min = 8, max = 72) String password,
      @NotBlank @Size(max = 160) String fullName,
      @NotBlank @Size(max = 32) String phone,
      @NotBlank @Size(max = 200) String legalName,
      @NotBlank @Size(max = 120) String brandName,
      @Pattern(regexp = "\\d{10}", message = "VÖEN 10 rəqəmdən ibarət olmalıdır") String voen,
      String activityType,
      List<UUID> categoryIds) {}

  public record UpdateCompanyRequest(
      @Size(max = 200) String legalName,
      @NotBlank @Size(max = 120) String brandName,
      @Pattern(regexp = "\\d{10}", message = "VÖEN 10 rəqəmdən ibarət olmalıdır") String voen,
      String activityType,
      @Size(max = 5000) String description,
      @Size(max = 300) String address,
      UUID cityId,
      @Email @Size(max = 254) String email,
      @Size(max = 32) String phone,
      @Size(max = 200) String website,
      @Size(max = 200) String instagram,
      @Size(max = 200) String facebook,
      @Size(max = 32) String whatsapp,
      @Size(max = 160) String representativeName,
      @Size(max = 32) String representativePhone,
      @Size(max = 100) String representativePosition,
      UUID logoFileId,
      UUID coverFileId) {}

  public record CompanyView(
      UUID id, String legalName, String brandName, String slug, String voen, String activityType, String description,
      String address, UUID cityId, String email, String phone, String website, String instagram, String facebook,
      String whatsapp, String representativeName, String representativePhone, String representativePosition,
      UUID logoFileId, UUID coverFileId, String status, String statusReason, Instant submittedAt, Instant approvedAt,
      int holdHours, List<UUID> categoryIds, boolean emailVerified) {}

  public record SettingsRequest(@Min(1) @Max(720) int holdHours, List<UUID> categoryIds) {}

  public record DocumentRequest(@NotBlank String kind, @NotNull UUID fileId) {}

  public record DocumentView(UUID id, String kind, UUID fileId, String fileName, String status, String reviewNote, Instant createdAt) {}

  public record BankAccountRequest(
      @NotBlank @Size(max = 120) String bankName,
      @NotBlank @Size(max = 200) String accountHolder,
      @NotBlank @Size(max = 34) String iban,
      @Size(max = 11) String swift,
      @NotBlank @Size(min = 3, max = 3) String currency,
      boolean primary) {}

  public record BankAccountView(UUID id, String bankName, String accountHolder, String iban, String swift, String currency, boolean primary) {}

  public record HistoryItem(String fromStatus, String toStatus, String reason, UUID actorUserId, String actorName, Instant createdAt) {}

  public record ReviewRequest(@NotBlank String action, @Size(max = 2000) String reason) {}

  public record DocumentReviewRequest(@NotBlank String status, @Size(max = 500) String note) {}

  public record CompanyCard(UUID id, String brandName, String slug, String description, UUID logoFileId, UUID coverFileId, String city, long activeTours) {}

  public record PublicCompany(
      UUID id, String brandName, String slug, String description, String activityType, String address, String city, String phone,
      String email, String website, String instagram, String facebook, String whatsapp, UUID logoFileId, UUID coverFileId,
      long activeTours, Instant verifiedSince, List<String> categories) {}
}
