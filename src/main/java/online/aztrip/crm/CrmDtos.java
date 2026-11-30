package online.aztrip.crm;

import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class CrmDtos {
  private CrmDtos() {}

  // ---- customers ----
  public record CustomerRequest(
      @NotBlank @Size(max = 160) String fullName, @Size(max = 32) String phone, @Email @Size(max = 254) String email, LocalDate birthDate, String source, UUID assignedMemberId, @Size(max = 5000) String notes) {}

  public record CustomerRow(UUID id, String fullName, String phone, String email, String source, UUID assignedMemberId, String assignedName, long bookings, Instant createdAt) {}

  public record Money(String currency, BigDecimal amount) {}

  public record CustomerOverview(
      UUID id, String fullName, String phone, String email, LocalDate birthDate, String source, UUID assignedMemberId, String assignedName, String notes, boolean hasAccount, Instant createdAt,
      List<Money> billed, List<Money> paid, List<Money> outstanding, long bookingCount, long leadCount) {}

  public record CustomerBooking(UUID id, String code, String serviceTitle, String status, String paymentStatus, String currency, BigDecimal total, BigDecimal paid, java.time.LocalDate serviceDate, Instant createdAt) {}

  public record CustomerLead(UUID id, String title, String status, BigDecimal amount, String currency, Instant createdAt) {}

  // ---- leads ----
  public record LeadRequest(
      @NotBlank @Size(max = 200) String title, @NotBlank @Size(max = 160) String contactName, @Size(max = 32) String contactPhone, @Email @Size(max = 254) String contactEmail, UUID customerId,
      String source, UUID assignedMemberId, @Size(max = 5000) String interest, @Size(max = 200) String destination, @Min(1) @Max(500) Integer travelers, LocalDate expectedDate,
      @DecimalMin("0") BigDecimal amount, @Size(min = 3, max = 3) String currency, UUID tourId, Instant nextFollowUpAt) {}

  public record LeadCard(UUID id, String title, String contactName, String contactPhone, String status, String source, UUID assignedMemberId, String assignedName, BigDecimal amount, String currency,
      Instant nextFollowUpAt, boolean overdue, LocalDate expectedDate, Integer travelers, Instant createdAt, double position) {}

  public record LeadDetail(LeadCard card, String contactEmail, UUID customerId, String interest, String destination, UUID tourId, String lostReason, String lostNote, UUID bookingId, UUID travelRequestId,
      Instant closedAt, List<ActivityView> activities, List<TaskView> tasks) {}

  public record ActivityView(UUID id, String kind, String body, String actorName, Instant createdAt) {}

  public record ActivityRequest(@NotBlank String kind, @NotBlank @Size(max = 5000) String body) {}

  public record MoveRequest(@NotBlank String status, UUID beforeLeadId, UUID afterLeadId, String lostReason, @Size(max = 500) String lostNote) {}

  public record AssignRequest(UUID memberId) {}

  public record FollowUpRequest(Instant at) {}

  public record Column(String status, long count, List<Money> totals, List<LeadCard> cards, boolean hasMore) {}

  public record Pipeline(List<Column> columns) {}

  public record InquiryRequest(
      @NotBlank @Size(max = 160) String name, @NotBlank @Size(max = 32) String phone, @Email @Size(max = 254) String email, @NotBlank @Size(max = 2000) String message, UUID tourId, String companySlug) {}

  // ---- tasks ----
  public record TaskRequest(@NotBlank @Size(max = 200) String title, @Size(max = 4000) String description, String priority, UUID assigneeMemberId, Instant dueAt, UUID leadId, UUID customerId, UUID bookingId) {}

  public record TaskView(UUID id, String title, String description, String priority, UUID assigneeMemberId, String assigneeName, Instant dueAt, Instant completedAt, UUID leadId, UUID customerId, UUID bookingId, boolean overdue) {}

  public record Stats(Map<String, Long> byStatus) {}
}
