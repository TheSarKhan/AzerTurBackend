package online.aztrip.booking;

import jakarta.validation.Valid;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import online.aztrip.booking.BookingDtos.*;
import online.aztrip.booking.BookingQueryService.Filter;
import online.aztrip.common.PageResponse;
import online.aztrip.common.Paging;
import online.aztrip.identity.UserType;
import online.aztrip.security.CurrentUser;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

public class BookingControllers {
  private BookingControllers() {}

  @RestController
  @RequestMapping("/api/v1/public/bookings")
  @RequiredArgsConstructor
  public static class PublicBookings {
    private final BookingService service;
    private final BookingQueryService queries;

    /** Guests and signed-in customers book the same way; send an Idempotency-Key header to make retries safe. */
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public BookingConfirmation create(@Valid @RequestBody CreateBookingRequest r, @RequestHeader(value = "Idempotency-Key", required = false) String key) {
      UUID account = CurrentUser.optional().filter(p -> p.type() == UserType.CUSTOMER).map(p -> p.userId()).orElse(null);
      return service.createPublic(r, key, account);
    }

    @PostMapping("/track")
    public TrackingView track(@Valid @RequestBody TrackRequest r) {
      return queries.trackByCode(r.code(), r.contact());
    }

    @PostMapping("/cancel-request")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public Map<String, String> cancel(@Valid @RequestBody CancelRequest r) {
      service.requestCancellation(service.findByCodeAndContact(r.code(), r.contact()), r.reason());
      return Map.of("status", "requested");
    }
  }

  @RestController
  @RequestMapping("/api/v1/me/bookings")
  @RequiredArgsConstructor
  public static class MyBookings {
    private final BookingService service;
    private final BookingQueryService queries;

    @GetMapping
    public PageResponse<CustomerBookingRow> list(@RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
      return queries.forAccount(CurrentUser.userId(), Paging.of(page, size));
    }

    @GetMapping("/{id}")
    public TrackingView get(@PathVariable UUID id) {
      return queries.track(queries.ownedByAccount(CurrentUser.userId(), id));
    }

    @PostMapping("/claim")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void claim(@Valid @RequestBody ClaimRequest r) {
      service.claim(CurrentUser.userId(), r.code(), r.contact());
    }

    @PostMapping("/{id}/cancel-request")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public Map<String, String> cancel(@PathVariable UUID id, @RequestBody(required = false) Map<String, String> body) {
      service.requestCancellation(queries.ownedByAccount(CurrentUser.userId(), id), body == null ? null : body.get("reason"));
      return Map.of("status", "requested");
    }
  }

  @RestController
  @RequestMapping("/api/v1/business/bookings")
  @RequiredArgsConstructor
  public static class BusinessBookings {
    private final BookingService service;
    private final BookingQueryService queries;

    private Filter filter(String q, String status, String paymentStatus, String source, UUID tourId, UUID assignee, UUID customerId, LocalDate createdFrom, LocalDate createdTo, LocalDate serviceFrom, LocalDate serviceTo) {
      return new Filter(q, status, paymentStatus, source, tourId, assignee, customerId, createdFrom, createdTo, serviceFrom, serviceTo);
    }

    @GetMapping
    @PreAuthorize("hasAuthority('bookings.view')")
    public PageResponse<BookingRow> list(@RequestParam(required = false) String q, @RequestParam(required = false) String status, @RequestParam(required = false) String paymentStatus,
        @RequestParam(required = false) String source, @RequestParam(required = false) UUID tourId, @RequestParam(required = false) UUID assignee, @RequestParam(required = false) UUID customerId,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate createdFrom, @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate createdTo,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate serviceFrom, @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate serviceTo,
        @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size, @RequestParam(required = false) String sort) {
      return queries.list(CurrentUser.companyId(), filter(q, status, paymentStatus, source, tourId, assignee, customerId, createdFrom, createdTo, serviceFrom, serviceTo), Paging.of(page, size), sort);
    }

    @GetMapping("/export")
    @PreAuthorize("hasAuthority('bookings.export')")
    public ResponseEntity<String> export(@RequestParam(required = false) String q, @RequestParam(required = false) String status, @RequestParam(required = false) String paymentStatus,
        @RequestParam(required = false) String source, @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate createdFrom, @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate createdTo) {
      return ResponseEntity.ok().contentType(new MediaType("text", "csv", java.nio.charset.StandardCharsets.UTF_8)).header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"bookings.csv\"")
          .body(queries.exportCsv(CurrentUser.companyId(), filter(q, status, paymentStatus, source, null, null, null, createdFrom, createdTo, null, null)));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('bookings.create')")
    public BookingDetail create(@Valid @RequestBody ManualBookingRequest r) {
      UUID id = service.createManual(CurrentUser.approvedCompanyId(), r, null);
      return queries.detail(CurrentUser.companyId(), id);
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('bookings.view')")
    public BookingDetail get(@PathVariable UUID id) {
      return queries.detail(CurrentUser.companyId(), id);
    }

    @PatchMapping("/{id}")
    @PreAuthorize("hasAuthority('bookings.update')")
    public BookingDetail update(@PathVariable UUID id, @Valid @RequestBody UpdateBookingRequest r) {
      service.update(CurrentUser.companyId(), id, r);
      return queries.detail(CurrentUser.companyId(), id);
    }

    @PostMapping("/{id}/actions")
    @PreAuthorize("hasAuthority('bookings.confirm')")
    public BookingDetail act(@PathVariable UUID id, @Valid @RequestBody ActionRequest r) {
      service.act(CurrentUser.companyId(), id, r.action(), r.reason());
      return queries.detail(CurrentUser.companyId(), id);
    }

    @PutMapping("/{id}/travelers")
    @PreAuthorize("hasAuthority('bookings.update')")
    public BookingDetail travelers(@PathVariable UUID id, @Valid @RequestBody List<@Valid TravelerInput> r) {
      service.replaceTravelers(CurrentUser.companyId(), id, r);
      return queries.detail(CurrentUser.companyId(), id);
    }

    @GetMapping("/{id}/travelers/{travelerId}/passport")
    @PreAuthorize("hasAuthority('bookings.update')")
    public Map<String, String> passport(@PathVariable UUID id, @PathVariable UUID travelerId) {
      return Map.of("passportNumber", String.valueOf(service.revealPassport(CurrentUser.companyId(), id, travelerId)));
    }

    @PostMapping("/{id}/notes")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('bookings.update')")
    public BookingDetail note(@PathVariable UUID id, @Valid @RequestBody NoteRequest r) {
      service.addNote(CurrentUser.companyId(), id, r.body());
      return queries.detail(CurrentUser.companyId(), id);
    }

    @PostMapping("/{id}/documents")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('bookings.update')")
    public BookingDetail addDocument(@PathVariable UUID id, @Valid @RequestBody DocumentRequest r) {
      service.addDocument(CurrentUser.companyId(), id, r);
      return queries.detail(CurrentUser.companyId(), id);
    }

    @DeleteMapping("/{id}/documents/{documentId}")
    @PreAuthorize("hasAuthority('bookings.update')")
    public BookingDetail deleteDocument(@PathVariable UUID id, @PathVariable UUID documentId) {
      service.deleteDocument(CurrentUser.companyId(), id, documentId);
      return queries.detail(CurrentUser.companyId(), id);
    }

    @PostMapping("/{id}/payments")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('payments.record')")
    public BookingDetail pay(@PathVariable UUID id, @Valid @RequestBody PaymentRequest r) {
      service.recordPayment(CurrentUser.companyId(), id, r);
      return queries.detail(CurrentUser.companyId(), id);
    }

    @PostMapping("/{id}/payments/{paymentId}/void")
    @PreAuthorize("hasAuthority('payments.record')")
    public BookingDetail voidPayment(@PathVariable UUID id, @PathVariable UUID paymentId, @Valid @RequestBody VoidRequest r) {
      service.voidPayment(CurrentUser.companyId(), id, paymentId, r.reason());
      return queries.detail(CurrentUser.companyId(), id);
    }

    @PostMapping("/{id}/refunds")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('payments.record')")
    public BookingDetail refund(@PathVariable UUID id, @Valid @RequestBody RefundRequest r) {
      service.requestRefund(CurrentUser.companyId(), id, r);
      return queries.detail(CurrentUser.companyId(), id);
    }

    @PostMapping("/{id}/refunds/{refundId}/complete")
    @PreAuthorize("hasAuthority('payments.record')")
    public BookingDetail completeRefund(@PathVariable UUID id, @PathVariable UUID refundId, @Valid @RequestBody CompleteRefundRequest r) {
      service.completeRefund(CurrentUser.companyId(), id, refundId, r);
      return queries.detail(CurrentUser.companyId(), id);
    }

    @PostMapping("/{id}/refunds/{refundId}/cancel")
    @PreAuthorize("hasAuthority('payments.record')")
    public BookingDetail cancelRefund(@PathVariable UUID id, @PathVariable UUID refundId) {
      service.cancelRefund(CurrentUser.companyId(), id, refundId);
      return queries.detail(CurrentUser.companyId(), id);
    }
  }
}
