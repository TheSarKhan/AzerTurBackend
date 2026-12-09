package online.aztrip.platform;

import jakarta.validation.Valid;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import online.aztrip.common.PageResponse;
import online.aztrip.common.Paging;
import online.aztrip.platform.PlatformDtos.*;
import online.aztrip.security.CurrentUser;
import online.aztrip.settlement.SettlementService;
import online.aztrip.settlement.SettlementService.*;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

public class PlatformControllers {
  private PlatformControllers() {}

  private static final String ISO = "yyyy-MM-dd";

  @RestController
  @RequestMapping("/api/v1/public")
  @RequiredArgsConstructor
  public static class Public {
    private final SupportService support;
    private final PlatformServices services;

    @PostMapping("/contact")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, String> contact(@Valid @RequestBody PublicContactRequest r) {
      return Map.of("code", support.publicContact(r));
    }

    @GetMapping("/content/pages/{kind}/{slug}")
    public ResponseEntity<PageView> page(@PathVariable String kind, @PathVariable String slug, @RequestParam(required = false) String locale) {
      return ResponseEntity.ok().cacheControl(CacheControl.maxAge(java.time.Duration.ofMinutes(5)).cachePublic()).body(services.publicPage(kind, slug, locale));
    }

    @GetMapping("/content/pages/{kind}")
    public ResponseEntity<List<PageView>> pages(@PathVariable String kind, @RequestParam(required = false) String locale) {
      return ResponseEntity.ok().cacheControl(CacheControl.maxAge(java.time.Duration.ofMinutes(5)).cachePublic()).body(services.publicPages(kind, locale));
    }

    @GetMapping("/content/faq")
    public ResponseEntity<List<FaqView>> faq(@RequestParam(required = false) String audience, @RequestParam(required = false) String locale) {
      return ResponseEntity.ok().cacheControl(CacheControl.maxAge(java.time.Duration.ofMinutes(5)).cachePublic()).body(services.faq(audience, locale));
    }
  }

  @RestController
  @RequestMapping("/api/v1/me/support")
  @RequiredArgsConstructor
  public static class CustomerSupport {
    private final SupportService support;

    @GetMapping
    public PageResponse<TicketRow> list(@RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
      return support.list(CurrentUser.userId(), null, null, null, null, null, Paging.of(page, size));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public TicketDetail create(@Valid @RequestBody TicketRequest r) {
      return support.createForCustomer(r);
    }

    @GetMapping("/{id}")
    public TicketDetail get(@PathVariable UUID id) {
      support.assertOwner(id, CurrentUser.userId(), null);
      return support.detail(id, false);
    }

    @PostMapping("/{id}/messages")
    public TicketDetail reply(@PathVariable UUID id, @Valid @RequestBody MessageRequest r) {
      support.assertOwner(id, CurrentUser.userId(), null);
      return support.reply(id, r, false);
    }
  }

  @RestController
  @RequestMapping("/api/v1/business/support")
  @RequiredArgsConstructor
  public static class BusinessSupport {
    private final SupportService support;

    @GetMapping
    @PreAuthorize("hasAuthority('settings.view')")
    public PageResponse<TicketRow> list(@RequestParam(required = false) String status, @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
      return support.list(null, CurrentUser.companyId(), status, null, null, null, Paging.of(page, size));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('settings.view')")
    public TicketDetail create(@Valid @RequestBody TicketRequest r) {
      return support.createForCompany(CurrentUser.companyId(), r);
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('settings.view')")
    public TicketDetail get(@PathVariable UUID id) {
      support.assertOwner(id, null, CurrentUser.companyId());
      return support.detail(id, false);
    }

    @PostMapping("/{id}/messages")
    @PreAuthorize("hasAuthority('settings.view')")
    public TicketDetail reply(@PathVariable UUID id, @Valid @RequestBody MessageRequest r) {
      support.assertOwner(id, null, CurrentUser.companyId());
      return support.reply(id, r, false);
    }
  }

  @RestController
  @RequestMapping("/api/v1/business/audit")
  @RequiredArgsConstructor
  public static class BusinessAudit {
    private final PlatformServices services;

    /** A company owner can review who changed what inside their own company. */
    @GetMapping
    @PreAuthorize("hasAuthority('settings.update')")
    public PageResponse<AuditRow> list(@RequestParam(required = false) String action, @RequestParam(required = false) String entityType, @RequestParam(required = false) String entityId,
        @RequestParam(required = false) @DateTimeFormat(pattern = ISO) LocalDate from, @RequestParam(required = false) @DateTimeFormat(pattern = ISO) LocalDate to,
        @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
      return services.audit(CurrentUser.companyId(), null, action, entityType, entityId, from, to, Paging.of(page, size));
    }
  }

  @RestController
  @RequestMapping("/api/v1/admin")
  @RequiredArgsConstructor
  public static class Admin {
    private final SupportService support;
    private final PlatformServices services;
    private final SettlementService settlements;

    @GetMapping("/dashboard")
    @PreAuthorize("hasAuthority('platform.dashboard.view')")
    public AdminDashboard dashboard(@RequestParam(required = false) @DateTimeFormat(pattern = ISO) LocalDate from, @RequestParam(required = false) @DateTimeFormat(pattern = ISO) LocalDate to) {
      return services.dashboard(from, to);
    }

    @GetMapping("/customers")
    @PreAuthorize("hasAuthority('platform.customers.view')")
    public PageResponse<AdminCustomerRow> customers(@RequestParam(required = false) String q, @RequestParam(required = false) String status, @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
      return services.customers(q, status, Paging.of(page, size));
    }

    @PutMapping("/customers/{id}/status")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('platform.customers.view') and hasAuthority('platform.support.manage')")
    public void customerStatus(@PathVariable UUID id, @Valid @RequestBody StatusRequest r) {
      services.setCustomerStatus(id, r.status());
    }

    @GetMapping("/bookings")
    @PreAuthorize("hasAuthority('platform.bookings.view')")
    public PageResponse<AdminBookingRow> bookings(@RequestParam(required = false) String status, @RequestParam(required = false) String source, @RequestParam(required = false) UUID companyId,
        @RequestParam(required = false) String q, @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
      return services.bookings(status, source, companyId, q, Paging.of(page, size));
    }

    @GetMapping("/audit")
    @PreAuthorize("hasAuthority('platform.audit.view')")
    public PageResponse<AuditRow> audit(@RequestParam(required = false) UUID companyId, @RequestParam(required = false) UUID actor, @RequestParam(required = false) String action, @RequestParam(required = false) String entityType,
        @RequestParam(required = false) String entityId, @RequestParam(required = false) @DateTimeFormat(pattern = ISO) LocalDate from, @RequestParam(required = false) @DateTimeFormat(pattern = ISO) LocalDate to,
        @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
      return services.audit(companyId, actor, action, entityType, entityId, from, to, Paging.of(page, size));
    }

    // ---- support ----
    @GetMapping("/support")
    @PreAuthorize("hasAuthority('platform.support.view')")
    public PageResponse<TicketRow> tickets(@RequestParam(required = false) String status, @RequestParam(required = false) String q, @RequestParam(required = false) String category, @RequestParam(required = false) UUID assignee,
        @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
      return support.list(null, null, status, q, category, assignee, Paging.of(page, size));
    }

    @GetMapping("/support/{id}")
    @PreAuthorize("hasAuthority('platform.support.view')")
    public TicketDetail ticket(@PathVariable UUID id) {
      return support.detail(id, true);
    }

    @PostMapping("/support/{id}/messages")
    @PreAuthorize("hasAuthority('platform.support.manage')")
    public TicketDetail reply(@PathVariable UUID id, @Valid @RequestBody MessageRequest r) {
      return support.reply(id, r, true);
    }

    @PutMapping("/support/{id}/status")
    @PreAuthorize("hasAuthority('platform.support.manage')")
    public TicketDetail status(@PathVariable UUID id, @Valid @RequestBody StatusRequest r) {
      return support.setStatus(id, r.status());
    }

    @PutMapping("/support/{id}/assignee")
    @PreAuthorize("hasAuthority('platform.support.manage')")
    public TicketDetail assign(@PathVariable UUID id, @RequestBody AssignRequest r) {
      return support.assign(id, r.adminUserId());
    }

    // ---- content ----
    @GetMapping("/content/pages")
    @PreAuthorize("hasAuthority('platform.content.manage')")
    public List<PageView> pages() {
      return services.adminPages();
    }

    @PostMapping("/content/pages")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('platform.content.manage')")
    public PageView createPage(@Valid @RequestBody PlatformDtos.PageRequest r) {
      return services.savePage(null, r);
    }

    @PutMapping("/content/pages/{id}")
    @PreAuthorize("hasAuthority('platform.content.manage')")
    public PageView updatePage(@PathVariable UUID id, @Valid @RequestBody PlatformDtos.PageRequest r) {
      return services.savePage(id, r);
    }

    @GetMapping("/content/faq")
    @PreAuthorize("hasAuthority('platform.content.manage')")
    public List<FaqView> adminFaq() {
      return services.adminFaq();
    }

    @PostMapping("/content/faq")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('platform.content.manage')")
    public FaqView createFaq(@Valid @RequestBody FaqRequest r) {
      return services.saveFaq(null, r);
    }

    @PutMapping("/content/faq/{id}")
    @PreAuthorize("hasAuthority('platform.content.manage')")
    public FaqView updateFaq(@PathVariable UUID id, @Valid @RequestBody FaqRequest r) {
      return services.saveFaq(id, r);
    }

    @DeleteMapping("/content/faq/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('platform.content.manage')")
    public void deleteFaq(@PathVariable UUID id) {
      services.deleteFaq(id);
    }

    // ---- premium ----
    @GetMapping("/promotions")
    @PreAuthorize("hasAuthority('platform.premium.manage')")
    public PageResponse<PromotionView> promotions(@RequestParam(required = false) String kind, @RequestParam(required = false) String status, @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
      return services.promotions(kind, status, Paging.of(page, size));
    }

    @PostMapping("/promotions")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('platform.premium.manage')")
    public PromotionView createPromotion(@Valid @RequestBody PromotionRequest r) {
      return services.savePromotion(null, r);
    }

    @PutMapping("/promotions/{id}")
    @PreAuthorize("hasAuthority('platform.premium.manage')")
    public PromotionView updatePromotion(@PathVariable UUID id, @Valid @RequestBody PromotionRequest r) {
      return services.savePromotion(id, r);
    }

    @DeleteMapping("/promotions/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('platform.premium.manage')")
    public void deletePromotion(@PathVariable UUID id) {
      services.deletePromotion(id);
    }

    // ---- commission and settlements ----
    @GetMapping("/commission/rules")
    @PreAuthorize("hasAuthority('platform.commission.view')")
    public List<RuleView> rules() {
      return settlements.rules();
    }

    @PostMapping("/commission/rules")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('platform.commission.manage')")
    public RuleView createRule(@Valid @RequestBody RuleRequest r) {
      return settlements.saveRule(null, r);
    }

    @PutMapping("/commission/rules/{id}")
    @PreAuthorize("hasAuthority('platform.commission.manage')")
    public RuleView updateRule(@PathVariable UUID id, @Valid @RequestBody RuleRequest r) {
      return settlements.saveRule(id, r);
    }

    @DeleteMapping("/commission/rules/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('platform.commission.manage')")
    public void deleteRule(@PathVariable UUID id) {
      settlements.deleteRule(id);
    }

    @GetMapping("/commission/preview")
    @PreAuthorize("hasAuthority('platform.commission.view')")
    public Preview preview(@RequestParam UUID companyId, @RequestParam(required = false) UUID categoryId) {
      return settlements.preview(companyId, categoryId);
    }

    @GetMapping("/commission/records")
    @PreAuthorize("hasAuthority('platform.commission.view')")
    public PageResponse<CommissionAdminRow> records(@RequestParam(required = false) String status, @RequestParam(required = false) UUID companyId, @RequestParam(required = false) @DateTimeFormat(pattern = ISO) LocalDate from,
        @RequestParam(required = false) @DateTimeFormat(pattern = ISO) LocalDate to, @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
      return settlements.records(status, companyId, from, to, Paging.of(page, size));
    }

    @PostMapping("/commission/records/{id}/resolve")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('platform.settlements.manage')")
    public void resolve(@PathVariable UUID id, @Valid @RequestBody ResolveRequest r) {
      settlements.resolveDispute(id, r);
    }

    @GetMapping("/settlements")
    @PreAuthorize("hasAuthority('platform.commission.view')")
    public PageResponse<online.aztrip.settlement.SettlementService.SettlementRow> settlements(@RequestParam(required = false) String status, @RequestParam(required = false) UUID companyId,
        @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
      return settlements.list(status, companyId, Paging.of(page, size));
    }

    @PostMapping("/settlements/generate")
    @PreAuthorize("hasAuthority('platform.settlements.manage')")
    public List<online.aztrip.settlement.SettlementService.SettlementRow> generate(@Valid @RequestBody GenerateRequest r) {
      return settlements.generate(r);
    }

    @GetMapping("/settlements/{id}")
    @PreAuthorize("hasAuthority('platform.commission.view')")
    public SettlementDetail settlement(@PathVariable UUID id) {
      return settlements.detail(id);
    }

    @PostMapping("/settlements/{id}/issue")
    @PreAuthorize("hasAuthority('platform.settlements.manage')")
    public online.aztrip.settlement.SettlementService.SettlementRow issue(@PathVariable UUID id) {
      return settlements.issue(id);
    }

    @PostMapping("/settlements/{id}/payments")
    @PreAuthorize("hasAuthority('platform.settlements.manage')")
    public SettlementDetail pay(@PathVariable UUID id, @Valid @RequestBody SettlementService.PaymentRequest r) {
      return settlements.pay(id, r);
    }

    @DeleteMapping("/settlements/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('platform.settlements.manage')")
    public void cancel(@PathVariable UUID id) {
      settlements.cancel(id);
    }
  }
}
