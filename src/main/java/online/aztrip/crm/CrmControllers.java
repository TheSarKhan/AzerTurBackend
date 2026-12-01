package online.aztrip.crm;

import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import online.aztrip.common.ApiException;
import online.aztrip.common.PageResponse;
import online.aztrip.common.Paging;
import online.aztrip.crm.CrmDtos.*;
import online.aztrip.security.CurrentUser;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

public class CrmControllers {
  private CrmControllers() {}

  @RestController
  @RequestMapping("/api/v1/business/customers")
  @RequiredArgsConstructor
  public static class Customers {
    private final CustomerService service;

    @GetMapping
    @PreAuthorize("hasAuthority('customers.view')")
    public PageResponse<CustomerRow> list(@RequestParam(required = false) String q, @RequestParam(required = false) String source, @RequestParam(required = false) UUID assignee,
        @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size, @RequestParam(required = false) String sort) {
      return service.list(CurrentUser.companyId(), q, source, assignee, Paging.of(page, size), sort);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('customers.create')")
    public CustomerOverview create(@Valid @RequestBody CustomerRequest r, @RequestParam(defaultValue = "false") boolean force) {
      return service.create(CurrentUser.companyId(), r, force);
    }

    @GetMapping("/export")
    @PreAuthorize("hasAuthority('customers.export')")
    public ResponseEntity<String> export() {
      return ResponseEntity.ok().contentType(new MediaType("text", "csv", java.nio.charset.StandardCharsets.UTF_8))
          .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"customers.csv\"").body(service.exportCsv(CurrentUser.companyId()));
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('customers.view')")
    public CustomerOverview get(@PathVariable UUID id) {
      return service.overview(CurrentUser.companyId(), id);
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('customers.update')")
    public CustomerOverview update(@PathVariable UUID id, @Valid @RequestBody CustomerRequest r, @RequestParam(defaultValue = "false") boolean force) {
      return service.update(CurrentUser.companyId(), id, r, force);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('customers.delete')")
    public void delete(@PathVariable UUID id) {
      service.delete(CurrentUser.companyId(), id);
    }

    @GetMapping("/{id}/bookings")
    @PreAuthorize("hasAuthority('customers.view') and hasAuthority('bookings.view')")
    public List<CustomerBooking> bookings(@PathVariable UUID id) {
      return service.bookings(CurrentUser.companyId(), id);
    }

    @GetMapping("/{id}/leads")
    @PreAuthorize("hasAuthority('customers.view') and hasAuthority('leads.view')")
    public List<CustomerLead> leads(@PathVariable UUID id) {
      return service.leads(CurrentUser.companyId(), id);
    }
  }

  @RestController
  @RequestMapping("/api/v1/business/leads")
  @RequiredArgsConstructor
  public static class Leads {
    private final LeadService service;

    @GetMapping
    @PreAuthorize("hasAuthority('leads.view')")
    public PageResponse<LeadCard> list(@RequestParam(required = false) String status, @RequestParam(required = false) String source, @RequestParam(required = false) UUID assignee,
        @RequestParam(required = false) String q, @RequestParam(required = false) Boolean overdue, @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size,
        @RequestParam(required = false) String sort) {
      return service.list(CurrentUser.companyId(), status, source, assignee, q, overdue, Paging.of(page, size), sort);
    }

    @GetMapping("/pipeline")
    @PreAuthorize("hasAuthority('leads.view')")
    public Pipeline pipeline(@RequestParam(required = false) UUID assignee, @RequestParam(required = false) String q, @RequestParam(defaultValue = "30") int perColumn) {
      return service.pipeline(CurrentUser.companyId(), assignee, q, perColumn);
    }

    @GetMapping("/pipeline/{status}")
    @PreAuthorize("hasAuthority('leads.view')")
    public PageResponse<LeadCard> column(@PathVariable String status, @RequestParam(required = false) UUID assignee, @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
      return service.column(CurrentUser.companyId(), status, assignee, Paging.of(page, size));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('leads.create')")
    public LeadDetail create(@Valid @RequestBody LeadRequest r) {
      return service.create(CurrentUser.companyId(), r);
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('leads.view')")
    public LeadDetail get(@PathVariable UUID id) {
      return service.detail(CurrentUser.companyId(), id);
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('leads.update')")
    public LeadDetail update(@PathVariable UUID id, @Valid @RequestBody LeadRequest r) {
      return service.update(CurrentUser.companyId(), id, r);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('leads.delete')")
    public void delete(@PathVariable UUID id) {
      service.delete(CurrentUser.companyId(), id);
    }

    @PostMapping("/{id}/move")
    @PreAuthorize("hasAuthority('leads.update')")
    public LeadDetail move(@PathVariable UUID id, @Valid @RequestBody MoveRequest r) {
      return service.move(CurrentUser.companyId(), id, r);
    }

    @PutMapping("/{id}/assignee")
    @PreAuthorize("hasAuthority('leads.update')")
    public LeadDetail assign(@PathVariable UUID id, @RequestBody AssignRequest r) {
      return service.assign(CurrentUser.companyId(), id, r.memberId());
    }

    @PutMapping("/{id}/follow-up")
    @PreAuthorize("hasAuthority('leads.update')")
    public LeadDetail followUp(@PathVariable UUID id, @RequestBody FollowUpRequest r) {
      return service.setFollowUp(CurrentUser.companyId(), id, r.at());
    }

    @PostMapping("/{id}/activities")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('leads.update')")
    public LeadDetail activity(@PathVariable UUID id, @Valid @RequestBody ActivityRequest r) {
      return service.addActivity(CurrentUser.companyId(), id, r);
    }
  }

  @RestController
  @RequestMapping("/api/v1/business/tasks")
  @RequiredArgsConstructor
  public static class Tasks {
    private final TaskService service;

    @GetMapping
    @PreAuthorize("hasAuthority('tasks.manage') or hasAuthority('leads.view')")
    public PageResponse<TaskView> list(@RequestParam(required = false) UUID assignee, @RequestParam(required = false) String state, @RequestParam(required = false) UUID leadId,
        @RequestParam(required = false) UUID customerId, @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
      return service.list(CurrentUser.companyId(), assignee, state, leadId, customerId, Paging.of(page, size));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('tasks.manage')")
    public TaskView create(@Valid @RequestBody TaskRequest r) {
      return service.create(CurrentUser.companyId(), r);
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('tasks.manage')")
    public TaskView update(@PathVariable UUID id, @Valid @RequestBody TaskRequest r) {
      return service.update(CurrentUser.companyId(), id, r);
    }

    @PostMapping("/{id}/complete")
    @PreAuthorize("hasAuthority('tasks.manage')")
    public TaskView complete(@PathVariable UUID id) {
      return service.complete(CurrentUser.companyId(), id, true);
    }

    @PostMapping("/{id}/reopen")
    @PreAuthorize("hasAuthority('tasks.manage')")
    public TaskView reopen(@PathVariable UUID id) {
      return service.complete(CurrentUser.companyId(), id, false);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('tasks.manage')")
    public void delete(@PathVariable UUID id) {
      service.delete(CurrentUser.companyId(), id);
    }
  }

  @RestController
  @RequestMapping("/api/v1/public")
  @RequiredArgsConstructor
  public static class PublicInquiries {
    private final LeadService leads;
    private final JdbcClient jdbc;

    /** A visitor asks a company (optionally about one tour); it arrives as a lead in the company's pipeline. */
    @PostMapping("/inquiries")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public void inquiry(@Valid @RequestBody InquiryRequest r) {
      UUID companyId;
      if (r.tourId() != null)
        companyId = jdbc.sql("SELECT t.company_id FROM tours t JOIN companies c ON c.id = t.company_id AND c.status = 'APPROVED' WHERE t.id = :t AND t.status IN ('PUBLISHED','SOLD_OUT')").param("t", r.tourId()).query(UUID.class).optional()
            .orElseThrow(() -> ApiException.notFound("TOUR_NOT_FOUND", "Tur tapılmadı"));
      else if (r.companySlug() != null)
        companyId = jdbc.sql("SELECT id FROM companies WHERE slug = :s AND status = 'APPROVED'").param("s", r.companySlug()).query(UUID.class).optional().orElseThrow(() -> ApiException.notFound("COMPANY_NOT_FOUND", "Şirkət tapılmadı"));
      else throw ApiException.invalid("companySlug", "TARGET_REQUIRED", "Şirkət və ya tur göstərilməlidir");
      UUID userId = CurrentUser.optional().filter(p -> p.type() == online.aztrip.identity.UserType.CUSTOMER).map(p -> p.userId()).orElse(null);
      leads.inquiry(companyId, r.name(), r.phone(), r.email(), r.message(), r.tourId(), userId);
    }
  }
}
