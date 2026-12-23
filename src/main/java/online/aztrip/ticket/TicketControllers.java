package online.aztrip.ticket;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import online.aztrip.security.CurrentUser;
import online.aztrip.ticket.TicketService.*;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

public class TicketControllers {
  private TicketControllers() {}

  public record ScanRequest(@NotBlank @Size(max = 300) String code) {}

  /** What the ticket holder opens from the e-mail: no sign-in, the code in the link is the key. */
  @RestController
  @RequestMapping("/api/v1/public/tickets")
  @RequiredArgsConstructor
  public static class PublicTickets {
    private final TicketService service;

    @GetMapping("/sets/{key}")
    public SetView set(@PathVariable String key) {
      return service.publicSet(key);
    }

    @GetMapping("/{code}")
    public SingleView one(@PathVariable String code) {
      return service.publicOne(code);
    }
  }

  @RestController
  @RequestMapping("/api/v1/business/tickets")
  @RequiredArgsConstructor
  public static class BusinessTickets {
    private final TicketService service;

    @PostMapping("/scan")
    @PreAuthorize("hasAuthority('tickets.scan')")
    public ScanResult scan(@Valid @RequestBody ScanRequest r) {
      return service.scan(CurrentUser.approvedCompanyId(), r.code());
    }

    @GetMapping("/scans")
    @PreAuthorize("hasAuthority('tickets.scan')")
    public List<ScanLog> scans(@RequestParam(defaultValue = "20") int limit) {
      return service.recent(CurrentUser.companyId(), limit);
    }

    @GetMapping("/booking/{bookingId}")
    @PreAuthorize("hasAuthority('tickets.view')")
    public TicketList list(@PathVariable UUID bookingId) {
      return service.list(CurrentUser.companyId(), bookingId);
    }

    @PostMapping("/booking/{bookingId}/issue")
    @PreAuthorize("hasAuthority('tickets.manage')")
    @ResponseStatus(HttpStatus.CREATED)
    public TicketList issue(@PathVariable UUID bookingId) {
      UUID company = CurrentUser.approvedCompanyId();
      service.list(company, bookingId); // proves the booking is ours before anything is created
      service.issue(bookingId, false);
      return service.list(company, bookingId);
    }

    @PostMapping("/booking/{bookingId}/send")
    @PreAuthorize("hasAuthority('tickets.manage')")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public void send(@PathVariable UUID bookingId) {
      service.send(CurrentUser.approvedCompanyId(), bookingId);
    }

    @PostMapping("/{ticketId}/void")
    @PreAuthorize("hasAuthority('tickets.manage')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void voidOne(@PathVariable UUID ticketId) {
      service.voidOne(CurrentUser.approvedCompanyId(), ticketId);
    }

    @PostMapping("/{ticketId}/undo")
    @PreAuthorize("hasAuthority('tickets.manage')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void undo(@PathVariable UUID ticketId) {
      service.undo(CurrentUser.approvedCompanyId(), ticketId);
    }
  }
}
