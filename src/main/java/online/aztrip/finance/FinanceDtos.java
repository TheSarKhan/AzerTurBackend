package online.aztrip.finance;

import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import online.aztrip.crm.CrmDtos.Money;

public final class FinanceDtos {
  private FinanceDtos() {}

  public record CurrencySummary(String currency, BigDecimal revenue, BigDecimal refunds, BigDecimal expenses, BigDecimal profit, BigDecimal receivables, BigDecimal commissionDue, BigDecimal commissionPending) {}

  public record Summary(LocalDate from, LocalDate to, List<CurrencySummary> byCurrency) {}

  public record ExpenseRequest(@NotBlank String category, @NotNull @DecimalMin("0.01") BigDecimal amount, @NotBlank @Size(min = 3, max = 3) String currency, @NotNull LocalDate incurredOn,
      @Size(max = 160) String vendor, @Size(max = 500) String description, UUID bookingId) {}

  public record ExpenseView(UUID id, String category, BigDecimal amount, String currency, LocalDate incurredOn, String vendor, String description, UUID bookingId, String bookingCode, Instant createdAt) {}

  public record PaymentRow(UUID id, UUID bookingId, String bookingCode, String customerName, BigDecimal amount, String currency, String method, Instant paidAt, String reference, boolean voided) {}

  public record CommissionRow(UUID id, UUID bookingId, String bookingCode, String serviceTitle, String currency, BigDecimal baseAmount, BigDecimal percent, BigDecimal amount, BigDecimal paidAmount, String status,
      Instant accruedAt, UUID settlementId, String disputeNote) {}

  public record SettlementRow(UUID id, String code, String currency, LocalDate periodStart, LocalDate periodEnd, BigDecimal total, BigDecimal paid, String status, LocalDate dueDate, Instant issuedAt) {}

  public record DisputeRequest(@NotBlank @Size(max = 500) String note) {}

  // ---- dashboard ----
  public record Kpi(String key, long count, List<Money> amounts) {}

  public record SeriesPoint(LocalDate date, long bookings, List<Money> sales) {}

  public record Activity(String type, String title, String subtitle, String link, Instant at) {}

  public record UpcomingDeparture(UUID tourId, String title, LocalDate date, int capacity, int booked) {}

  public record Dashboard(LocalDate from, LocalDate to, long bookings, long newBookings, long confirmedBookings, long activeTours, long newLeads, long openTasks, long overdueTasks, List<Money> sales,
      List<Money> revenue, List<Money> refunds, List<Money> expenses, List<Money> receivables, List<SeriesPoint> series, List<Kpi> bySource, List<Activity> recent, List<UpcomingDeparture> upcoming) {}

  // ---- reports ----
  public record ReportRow(String key, String label, long count, String currency, BigDecimal amount) {}
}
