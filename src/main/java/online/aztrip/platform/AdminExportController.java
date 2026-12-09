package online.aztrip.platform;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import lombok.RequiredArgsConstructor;
import online.aztrip.audit.AuditService;
import online.aztrip.common.PageResponse;
import online.aztrip.common.Paging;
import online.aztrip.company.CompanyQueryService;
import online.aztrip.crm.CustomerService;
import online.aztrip.settlement.SettlementService;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

/** CSV downloads of the admin lists, for admins who hold the export permission and may also open the list itself. Every export is audited. */
@RestController
@RequestMapping("/api/v1/admin/export")
@RequiredArgsConstructor
public class AdminExportController {
  private static final int MAX_ROWS = 10_000;
  private static final String ISO = "yyyy-MM-dd";

  private final PlatformServices services;
  private final CompanyQueryService companies;
  private final SettlementService settlements;
  private final AuditService audit;

  @GetMapping("/companies")
  @PreAuthorize("hasAuthority('platform.export') and hasAuthority('platform.companies.view')")
  public ResponseEntity<String> companies(@RequestParam(required = false) String status, @RequestParam(required = false) String q) {
    return file("companies", List.of("Brend", "Hüquqi ad", "VÖEN", "Status", "Sahibin e-poçtu", "Tur sayı", "Göndərilib", "Yaradılıb"),
        p -> companies.adminList(status, q, p, null), r -> Arrays.asList(r.brandName(), r.legalName(), r.voen(), r.status(), r.ownerEmail(), String.valueOf(r.tours()), String.valueOf(r.submittedAt() == null ? "" : r.submittedAt()), String.valueOf(r.createdAt())));
  }

  @GetMapping("/customers")
  @PreAuthorize("hasAuthority('platform.export') and hasAuthority('platform.customers.view')")
  public ResponseEntity<String> customers(@RequestParam(required = false) String q, @RequestParam(required = false) String status) {
    return file("customers", List.of("Ad", "E-poçt", "Telefon", "Status", "E-poçt təsdiqi", "Rezervasiya sayı", "Qeydiyyat", "Son giriş"),
        p -> services.customers(q, status, p), r -> Arrays.asList(r.fullName(), r.email(), r.phone(), r.status(), String.valueOf(r.emailVerifiedAt() != null), String.valueOf(r.bookings()), String.valueOf(r.createdAt()), r.lastLoginAt() == null ? "" : r.lastLoginAt().toString()));
  }

  @GetMapping("/bookings")
  @PreAuthorize("hasAuthority('platform.export') and hasAuthority('platform.bookings.view')")
  public ResponseEntity<String> bookings(@RequestParam(required = false) String status, @RequestParam(required = false) String source, @RequestParam(required = false) UUID companyId, @RequestParam(required = false) String q) {
    return file("bookings", List.of("Kod", "Şirkət", "Xidmət", "Müştəri", "Status", "Ödəniş", "Mənbə", "Valyuta", "Məbləğ", "Komissiya", "Yaradılıb"),
        p -> services.bookings(status, source, companyId, q, p), r -> Arrays.asList(r.code(), r.companyName(), r.serviceTitle(), r.customerName(), r.status(), r.paymentStatus(), r.source(), r.currency(), String.valueOf(r.total()),
            r.commissionAmount() == null ? "" : r.commissionAmount().toPlainString(), String.valueOf(r.createdAt())));
  }

  @GetMapping("/commission-records")
  @PreAuthorize("hasAuthority('platform.export') and hasAuthority('platform.commission.view')")
  public ResponseEntity<String> records(@RequestParam(required = false) String status, @RequestParam(required = false) UUID companyId, @RequestParam(required = false) @DateTimeFormat(pattern = ISO) LocalDate from,
      @RequestParam(required = false) @DateTimeFormat(pattern = ISO) LocalDate to) {
    return file("commission-records", List.of("Rezervasiya", "Şirkət", "Valyuta", "Baza", "Faiz", "Komissiya", "Ödənilib", "Status", "Yaradılıb"),
        p -> settlements.records(status, companyId, from, to, p), r -> Arrays.asList(r.bookingCode(), r.companyName(), r.currency(), String.valueOf(r.baseAmount()), String.valueOf(r.percent()), String.valueOf(r.amount()),
            String.valueOf(r.paidAmount()), r.status(), String.valueOf(r.createdAt())));
  }

  @GetMapping("/audit")
  @PreAuthorize("hasAuthority('platform.export') and hasAuthority('platform.audit.view')")
  public ResponseEntity<String> audit(@RequestParam(required = false) UUID companyId, @RequestParam(required = false) UUID actor, @RequestParam(required = false) String action, @RequestParam(required = false) String entityType,
      @RequestParam(required = false) String entityId, @RequestParam(required = false) @DateTimeFormat(pattern = ISO) LocalDate from, @RequestParam(required = false) @DateTimeFormat(pattern = ISO) LocalDate to) {
    return file("audit", List.of("Vaxt", "İcra edən", "Növ", "Şirkət", "Əməliyyat", "Obyekt", "Obyekt ID", "IP", "Təfərrüat"),
        p -> services.audit(companyId, actor, action, entityType, entityId, from, to, p), r -> Arrays.asList(String.valueOf(r.createdAt()), r.actorName(), r.actorType(), r.companyName(), r.action(), r.entityType(), r.entityId(), r.ip(), r.detail()));
  }

  /** Pages through the list the same way the screen does, so the file holds exactly what the filters show. */
  private <T> ResponseEntity<String> file(String name, List<String> header, Function<Paging, PageResponse<T>> source, Function<T, List<String>> row) {
    StringBuilder sb = new StringBuilder("﻿");
    line(sb, header);
    int rows = 0;
    for (int page = 1; rows < MAX_ROWS; page++) {
      PageResponse<T> chunk = source.apply(new Paging(page, Paging.MAX_SIZE));
      for (T item : chunk.items()) {
        if (rows >= MAX_ROWS) break;
        line(sb, row.apply(item));
        rows++;
      }
      if (!chunk.hasNext()) break;
    }
    audit.log("export.downloaded", "EXPORT", name, null, rows + " sətir");
    return ResponseEntity.ok().contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
        .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + name + ".csv\"").body(sb.toString());
  }

  private static void line(StringBuilder sb, List<String> cells) {
    for (int i = 0; i < cells.size(); i++) {
      if (i > 0) sb.append(',');
      sb.append(CustomerService.csv(cells.get(i)));
    }
    sb.append('\n');
  }
}
