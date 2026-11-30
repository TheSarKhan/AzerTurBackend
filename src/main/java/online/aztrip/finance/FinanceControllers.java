package online.aztrip.finance;

import jakarta.validation.Valid;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import online.aztrip.common.PageResponse;
import online.aztrip.common.Paging;
import online.aztrip.crm.CustomerService;
import online.aztrip.finance.FinanceDtos.*;
import online.aztrip.security.CurrentUser;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

public class FinanceControllers {
  private FinanceControllers() {}

  private static final String ISO = "yyyy-MM-dd";

  @RestController
  @RequestMapping("/api/v1/business")
  @RequiredArgsConstructor
  public static class Business {
    private final FinanceService finance;
    private final DashboardService dashboard;

    @GetMapping("/dashboard")
    @PreAuthorize("hasAuthority('dashboard.view')")
    public Dashboard dashboard(@RequestParam(required = false) @DateTimeFormat(pattern = ISO) LocalDate from, @RequestParam(required = false) @DateTimeFormat(pattern = ISO) LocalDate to,
        @RequestParam(defaultValue = "false") boolean mine) {
      return dashboard.dashboard(CurrentUser.companyId(), from, to, mine ? CurrentUser.memberId() : null);
    }

    @GetMapping("/finance/summary")
    @PreAuthorize("hasAuthority('finance.view')")
    public Summary summary(@RequestParam(required = false) @DateTimeFormat(pattern = ISO) LocalDate from, @RequestParam(required = false) @DateTimeFormat(pattern = ISO) LocalDate to) {
      return finance.summary(CurrentUser.companyId(), from, to);
    }

    @GetMapping("/finance/payments")
    @PreAuthorize("hasAuthority('finance.view')")
    public PageResponse<PaymentRow> payments(@RequestParam(required = false) String method, @RequestParam(required = false) @DateTimeFormat(pattern = ISO) LocalDate from,
        @RequestParam(required = false) @DateTimeFormat(pattern = ISO) LocalDate to, @RequestParam(required = false) String q, @RequestParam(required = false) Boolean includeVoided,
        @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
      return finance.payments(CurrentUser.companyId(), method, from, to, q, includeVoided, Paging.of(page, size));
    }

    @GetMapping("/finance/expenses")
    @PreAuthorize("hasAuthority('finance.view')")
    public PageResponse<ExpenseView> expenses(@RequestParam(required = false) String category, @RequestParam(required = false) @DateTimeFormat(pattern = ISO) LocalDate from,
        @RequestParam(required = false) @DateTimeFormat(pattern = ISO) LocalDate to, @RequestParam(required = false) UUID bookingId, @RequestParam(required = false) String q,
        @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size, @RequestParam(required = false) String sort) {
      return finance.expenses(CurrentUser.companyId(), category, from, to, bookingId, q, Paging.of(page, size), sort);
    }

    @GetMapping("/finance/expenses/export")
    @PreAuthorize("hasAuthority('finance.export')")
    public ResponseEntity<String> exportExpenses(@RequestParam(required = false) String category, @RequestParam(required = false) @DateTimeFormat(pattern = ISO) LocalDate from,
        @RequestParam(required = false) @DateTimeFormat(pattern = ISO) LocalDate to) {
      return ResponseEntity.ok().contentType(new MediaType("text", "csv", java.nio.charset.StandardCharsets.UTF_8)).header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"expenses.csv\"")
          .body(finance.exportExpenses(CurrentUser.companyId(), category, from, to));
    }

    @PostMapping("/finance/expenses")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('finance.manage')")
    public ExpenseView createExpense(@Valid @RequestBody ExpenseRequest r) {
      return finance.createExpense(CurrentUser.companyId(), r);
    }

    @PutMapping("/finance/expenses/{id}")
    @PreAuthorize("hasAuthority('finance.manage')")
    public ExpenseView updateExpense(@PathVariable UUID id, @Valid @RequestBody ExpenseRequest r) {
      return finance.updateExpense(CurrentUser.companyId(), id, r);
    }

    @DeleteMapping("/finance/expenses/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('finance.manage')")
    public void deleteExpense(@PathVariable UUID id) {
      finance.deleteExpense(CurrentUser.companyId(), id);
    }

    @GetMapping("/finance/commissions")
    @PreAuthorize("hasAuthority('finance.view')")
    public PageResponse<CommissionRow> commissions(@RequestParam(required = false) String status, @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
      return finance.commissions(CurrentUser.companyId(), status, Paging.of(page, size));
    }

    @PostMapping("/finance/commissions/{id}/dispute")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('finance.manage')")
    public void dispute(@PathVariable UUID id, @Valid @RequestBody DisputeRequest r) {
      finance.dispute(CurrentUser.companyId(), id, r.note());
    }

    @GetMapping("/finance/settlements")
    @PreAuthorize("hasAuthority('finance.view')")
    public PageResponse<SettlementRow> settlements(@RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
      return finance.settlements(CurrentUser.companyId(), Paging.of(page, size));
    }

    @GetMapping("/reports/{type}")
    @PreAuthorize("hasAuthority('reports.view')")
    public List<ReportRow> report(@PathVariable String type, @RequestParam(required = false) String groupBy, @RequestParam(required = false) @DateTimeFormat(pattern = ISO) LocalDate from,
        @RequestParam(required = false) @DateTimeFormat(pattern = ISO) LocalDate to) {
      return dashboard.report(CurrentUser.companyId(), type, groupBy, from, to);
    }

    @GetMapping("/reports/{type}/export")
    @PreAuthorize("hasAuthority('reports.export')")
    public ResponseEntity<String> exportReport(@PathVariable String type, @RequestParam(required = false) String groupBy, @RequestParam(required = false) @DateTimeFormat(pattern = ISO) LocalDate from,
        @RequestParam(required = false) @DateTimeFormat(pattern = ISO) LocalDate to) {
      StringBuilder sb = new StringBuilder("﻿Açar,Ad,Say,Valyuta,Məbləğ\n");
      for (ReportRow r : dashboard.report(CurrentUser.companyId(), type, groupBy, from, to))
        sb.append(CustomerService.csv(r.key())).append(',').append(CustomerService.csv(r.label())).append(',').append(r.count()).append(',').append(r.currency()).append(',').append(r.amount()).append('\n');
      return ResponseEntity.ok().contentType(new MediaType("text", "csv", java.nio.charset.StandardCharsets.UTF_8)).header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"report-" + type + ".csv\"").body(sb.toString());
    }
  }
}
