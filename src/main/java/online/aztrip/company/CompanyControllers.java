package online.aztrip.company;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import online.aztrip.common.ClientInfo;
import online.aztrip.common.PageResponse;
import online.aztrip.common.Paging;
import online.aztrip.company.CompanyDtos.*;
import online.aztrip.company.CompanyQueryService.AdminCompanyRow;
import online.aztrip.identity.AuthDtos.AuthResponse;
import online.aztrip.security.CurrentUser;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

public class CompanyControllers {
  private CompanyControllers() {}

  @RestController
  @RequestMapping("/api/v1/public")
  @RequiredArgsConstructor
  public static class PublicCompanies {
    private final CompanyService service;
    private final CompanyQueryService queries;
    private final online.aztrip.common.AppProperties props;

    @PostMapping("/partners/register")
    @ResponseStatus(HttpStatus.CREATED)
    public AuthResponse register(@Valid @RequestBody PartnerRegistrationRequest r, HttpServletRequest req) {
      // it hands out a session and says whether an address is taken, so it stays closed unless switched on
      if (!props.getDev().isPartnerSignup()) throw online.aztrip.common.ApiException.notFound("NOT_FOUND", "Səhifə tapılmadı");
      return service.register(r, ClientInfo.from(req));
    }

    @PostMapping("/partners/apply")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, String> apply(@Valid @RequestBody PartnerRegistrationRequest r) {
      service.apply(r);
      return Map.of("status", "PENDING_REVIEW");
    }

    @GetMapping("/companies")
    public ResponseEntity<PageResponse<CompanyCard>> list(
        @RequestParam(required = false) String q, @RequestParam(required = false) UUID categoryId, @RequestParam(required = false) UUID cityId,
        @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size, @RequestParam(required = false) String sort) {
      return ResponseEntity.ok().cacheControl(CacheControl.maxAge(java.time.Duration.ofSeconds(60)).cachePublic())
          .body(queries.publicList(q, categoryId, cityId, Paging.of(page, size), sort));
    }

    @GetMapping("/companies/{slug}")
    public ResponseEntity<PublicCompany> detail(@PathVariable String slug) {
      return ResponseEntity.ok().cacheControl(CacheControl.maxAge(java.time.Duration.ofSeconds(60)).cachePublic()).body(queries.publicDetail(slug));
    }
  }

  @RestController
  @RequestMapping("/api/v1/business/company")
  @RequiredArgsConstructor
  public static class BusinessCompany {
    private final CompanyService service;

    @GetMapping
    @PreAuthorize("hasAuthority('settings.view')")
    public CompanyView get() {
      return service.view(CurrentUser.companyId());
    }

    @PutMapping
    @PreAuthorize("hasAuthority('settings.update')")
    public CompanyView update(@Valid @RequestBody UpdateCompanyRequest r) {
      return service.update(CurrentUser.companyId(), r);
    }

    @PutMapping("/settings")
    @PreAuthorize("hasAuthority('settings.update')")
    public CompanyView settings(@Valid @RequestBody SettingsRequest r) {
      return service.updateSettings(CurrentUser.companyId(), r);
    }

    @PostMapping("/submit")
    @PreAuthorize("hasAuthority('settings.update')")
    public CompanyView submit() {
      return service.submit(CurrentUser.companyId());
    }

    @GetMapping("/history")
    @PreAuthorize("hasAuthority('settings.view')")
    public List<HistoryItem> history() {
      return service.history(CurrentUser.companyId());
    }

    @GetMapping("/documents")
    @PreAuthorize("hasAuthority('settings.view')")
    public List<DocumentView> documents() {
      return service.documents(CurrentUser.companyId());
    }

    @PostMapping("/documents")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('settings.update')")
    public DocumentView addDocument(@Valid @RequestBody DocumentRequest r) {
      return service.addDocument(CurrentUser.companyId(), r);
    }

    @DeleteMapping("/documents/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('settings.update')")
    public void deleteDocument(@PathVariable UUID id) {
      service.deleteDocument(CurrentUser.companyId(), id);
    }

    @GetMapping("/bank-accounts")
    @PreAuthorize("hasAuthority('settings.view')")
    public List<BankAccountView> bankAccounts() {
      return service.bankAccounts(CurrentUser.companyId());
    }

    @PostMapping("/bank-accounts")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('settings.update')")
    public BankAccountView addBank(@Valid @RequestBody BankAccountRequest r) {
      return service.saveBankAccount(CurrentUser.companyId(), null, r);
    }

    @PutMapping("/bank-accounts/{id}")
    @PreAuthorize("hasAuthority('settings.update')")
    public BankAccountView updateBank(@PathVariable UUID id, @Valid @RequestBody BankAccountRequest r) {
      return service.saveBankAccount(CurrentUser.companyId(), id, r);
    }

    @DeleteMapping("/bank-accounts/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('settings.update')")
    public void deleteBank(@PathVariable UUID id) {
      service.deleteBankAccount(CurrentUser.companyId(), id);
    }
  }

  @RestController
  @RequestMapping("/api/v1/admin/companies")
  @RequiredArgsConstructor
  public static class AdminCompanies {
    private final CompanyService service;
    private final CompanyQueryService queries;

    public record AdminCompanyDetail(CompanyView company, List<DocumentView> documents, List<BankAccountView> bankAccounts, List<HistoryItem> history) {}

    @GetMapping
    @PreAuthorize("hasAuthority('platform.companies.view')")
    public PageResponse<AdminCompanyRow> list(
        @RequestParam(required = false) String status, @RequestParam(required = false) String q,
        @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size, @RequestParam(required = false) String sort) {
      return queries.adminList(status, q, Paging.of(page, size), sort);
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('platform.companies.view')")
    public AdminCompanyDetail detail(@PathVariable UUID id) {
      return new AdminCompanyDetail(service.view(id), service.documents(id), service.bankAccounts(id), service.history(id));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('platform.companies.review')")
    public CompanyView create(@Valid @RequestBody PartnerRegistrationRequest r) {
      return service.createByAdmin(r);
    }

    @PostMapping("/{id}/review")
    @PreAuthorize("hasAuthority('platform.companies.review')")
    public CompanyView review(@PathVariable UUID id, @Valid @RequestBody ReviewRequest r) {
      if (List.of("SUSPEND", "REACTIVATE", "DEACTIVATE").contains(r.action()) && !CurrentUser.has("platform.companies.suspend"))
        throw online.aztrip.common.ApiException.forbidden("FORBIDDEN", "Bu əməliyyat üçün icazəniz yoxdur");
      return service.review(id, r.action(), r.reason());
    }

    @PostMapping("/{id}/verify-email")
    @PreAuthorize("hasAuthority('platform.companies.review')")
    public CompanyView verifyEmail(@PathVariable UUID id) {
      return service.verifyOwnerEmail(id);
    }

    @PostMapping("/{id}/documents/{documentId}/review")
    @PreAuthorize("hasAuthority('platform.companies.review')")
    public DocumentView reviewDocument(@PathVariable UUID id, @PathVariable UUID documentId, @Valid @RequestBody DocumentReviewRequest r) {
      return service.reviewDocument(id, documentId, r.status(), r.note());
    }
  }
}
