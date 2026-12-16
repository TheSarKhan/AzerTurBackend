package online.aztrip.platform;

import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import online.aztrip.crm.CrmDtos.Money;

public final class PlatformDtos {
  private PlatformDtos() {}

  public record NotificationView(UUID id, String type, String title, String body, String link, boolean read, Instant createdAt) {}

  public record UnreadCount(long unread) {}

  public record TicketRequest(@NotBlank @Size(max = 200) String subject, @NotBlank @Size(max = 5000) String message, String category, UUID bookingId) {}

  public record PublicContactRequest(@NotBlank @Size(max = 160) String name, @Email @Size(max = 254) String email, @Size(max = 32) String phone, @NotBlank @Size(max = 200) String subject,
      @NotBlank @Size(max = 5000) String message, String category) {}

  public record MessageRequest(@NotBlank @Size(max = 5000) String body, boolean internal) {}

  public record TicketRow(UUID id, String code, String subject, String category, String status, String requesterType, String name, UUID companyId, String companyName, String assignedName, Instant createdAt, Instant updatedAt) {}

  public record MessageView(UUID id, String authorType, String authorName, String body, boolean internal, Instant createdAt) {}

  public record TicketDetail(TicketRow ticket, String email, String phone, UUID bookingId, String bookingCode, List<MessageView> messages) {}

  public record StatusRequest(@NotBlank String status) {}

  public record AssignRequest(UUID adminUserId) {}

  public record PageView(UUID id, String kind, String slug, String locale, String title, String body, int position, boolean published, Instant updatedAt) {}

  public record PageRequest(@NotBlank String kind, @NotBlank @Size(max = 80) String slug, String locale, @NotBlank @Size(max = 200) String title, @NotNull String body, int position, boolean published) {}

  public record FaqView(UUID id, String locale, String audience, String question, String answer, int position, boolean published) {}

  public record FaqRequest(String locale, String audience, @NotBlank @Size(max = 300) String question, @NotBlank @Size(max = 10000) String answer, int position, boolean published) {}

  public record PromotionRequest(
      @NotBlank String kind, UUID companyId, UUID tourId, @Size(max = 200) String title, @Size(max = 300) String subtitle, UUID imageFileId, @Size(max = 300) String linkUrl, @NotNull Instant startsAt, @NotNull Instant endsAt,
      int priority, String status, @DecimalMin("0") BigDecimal price, @Size(min = 3, max = 3) String currency, @Size(max = 1000) String note) {}

  public record PromotionView(UUID id, String kind, UUID companyId, String companyName, UUID tourId, String tourTitle, String title, String subtitle, UUID imageFileId, String linkUrl, Instant startsAt, Instant endsAt,
      int priority, String status, BigDecimal price, String currency, String note, boolean live) {}

  public record AuditRow(UUID id, UUID actorUserId, String actorName, String actorType, UUID companyId, String companyName, String action, String entityType, String entityId, String ip, String detail, Instant createdAt) {}

  // ---- admin dashboard ----
  public record AdminDashboard(
      LocalDate from, LocalDate to, List<Money> gmv, List<Money> commissionAccrued, List<Money> commissionCollected, List<Money> commissionOutstanding, long companiesApproved, long companiesPending, long toursPublished,
      long toursPending, long bookings, long bookingsMarketplace, long customers, long openRequests, long openTickets, List<DayPoint> series, List<StatusCount> companiesByStatus, CustomerStats customerStats) {}

  /** Who signed up on the marketplace (deleted accounts are not counted): all of them, except {@code added}, which is the chosen period. */
  public record CustomerStats(long added, long verified, long google, long booked) {}

  public record DayPoint(LocalDate date, long bookings, long signups, List<Money> gmv) {}

  public record StatusCount(String status, long count) {}

  public record AdminCustomerRow(UUID id, String fullName, String email, String phone, String status, Instant emailVerifiedAt, long bookings, Instant createdAt, Instant lastLoginAt) {}

  public record AdminBookingRow(UUID id, String code, String companyName, UUID companyId, String serviceTitle, String customerName, String status, String paymentStatus, String source, String currency, BigDecimal total,
      BigDecimal commissionAmount, Instant createdAt) {}
}
