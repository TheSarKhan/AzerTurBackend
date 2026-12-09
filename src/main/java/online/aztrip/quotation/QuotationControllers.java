package online.aztrip.quotation;

import jakarta.validation.Valid;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import online.aztrip.booking.BookingQueryService;
import online.aztrip.common.PageResponse;
import online.aztrip.common.Paging;
import online.aztrip.quotation.QuotationDtos.*;
import online.aztrip.security.CurrentUser;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

public class QuotationControllers {
  private QuotationControllers() {}

  /** A PDF as a download; never cached, because the offer can change or be withdrawn. */
  static ResponseEntity<byte[]> attachment(QuotationPdfService.Pdf pdf) {
    return ResponseEntity.ok()
        .contentType(MediaType.APPLICATION_PDF)
        .cacheControl(CacheControl.noStore())
        .header("X-Content-Type-Options", "nosniff")
        .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(pdf.filename(), java.nio.charset.StandardCharsets.UTF_8).build().toString())
        .body(pdf.bytes());
  }

  @RestController
  @RequestMapping("/api/v1/business/quotations")
  @RequiredArgsConstructor
  public static class Business {
    private final QuotationService service;
    private final BookingQueryService bookingQueries;

    @GetMapping
    @PreAuthorize("hasAuthority('quotations.view')")
    public PageResponse<QuotationRow> list(@RequestParam(required = false) String status, @RequestParam(required = false) String q, @RequestParam(required = false) UUID customerId,
        @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size, @RequestParam(required = false) String sort) {
      return service.list(CurrentUser.companyId(), status, q, customerId, Paging.of(page, size), sort);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('quotations.create')")
    public QuotationView create(@Valid @RequestBody QuotationRequest r) {
      return service.create(CurrentUser.companyId(), r);
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('quotations.view')")
    public QuotationView get(@PathVariable UUID id) {
      return service.view(CurrentUser.companyId(), id);
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('quotations.update')")
    public QuotationView update(@PathVariable UUID id, @Valid @RequestBody QuotationRequest r) {
      return service.update(CurrentUser.companyId(), id, r);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('quotations.delete')")
    public void delete(@PathVariable UUID id) {
      service.delete(CurrentUser.companyId(), id);
    }

    @PostMapping("/{id}/duplicate")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('quotations.create')")
    public QuotationView duplicate(@PathVariable UUID id) {
      return service.duplicate(CurrentUser.companyId(), id);
    }

    @PostMapping("/{id}/send")
    @PreAuthorize("hasAuthority('quotations.send')")
    public SendResult send(@PathVariable UUID id) {
      return service.send(CurrentUser.approvedCompanyId(), id);
    }

    @GetMapping("/{id}/pdf")
    @PreAuthorize("hasAuthority('quotations.view')")
    public ResponseEntity<byte[]> pdf(@PathVariable UUID id) {
      return attachment(service.businessPdf(CurrentUser.companyId(), id));
    }

    @PostMapping("/{id}/link")
    @PreAuthorize("hasAuthority('quotations.send')")
    public SendResult link(@PathVariable UUID id) {
      return service.relink(CurrentUser.approvedCompanyId(), id);
    }

    @PostMapping("/{id}/withdraw")
    @PreAuthorize("hasAuthority('quotations.send')")
    public QuotationView withdraw(@PathVariable UUID id) {
      return service.withdraw(CurrentUser.companyId(), id);
    }

    @PostMapping("/{id}/convert")
    @PreAuthorize("hasAuthority('quotations.update') and hasAuthority('bookings.create')")
    public online.aztrip.booking.BookingDtos.BookingDetail convert(@PathVariable UUID id, @RequestBody(required = false) ConvertRequest r) {
      UUID bookingId = service.convert(CurrentUser.approvedCompanyId(), id, r);
      return bookingQueries.detail(CurrentUser.companyId(), bookingId);
    }
  }

  @RestController
  @RequestMapping("/api/v1/public/offers")
  @RequiredArgsConstructor
  public static class Public {
    private final QuotationService service;

    @GetMapping("/{token}")
    public ResponseEntity<PublicOffer> view(@PathVariable String token) {
      return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.publicView(token));
    }

    @GetMapping("/{token}/pdf")
    public ResponseEntity<byte[]> pdf(@PathVariable String token) {
      return attachment(service.publicPdf(token));
    }

    @PostMapping("/{token}/accept")
    public PublicOffer accept(@PathVariable String token, @Valid @RequestBody DecisionRequest r) {
      return service.decide(token, true, r);
    }

    @PostMapping("/{token}/reject")
    public PublicOffer reject(@PathVariable String token, @RequestBody(required = false) DecisionRequest r) {
      return service.decide(token, false, r);
    }
  }
}
