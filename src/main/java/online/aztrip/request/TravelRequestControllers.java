package online.aztrip.request;

import jakarta.validation.Valid;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import online.aztrip.common.PageResponse;
import online.aztrip.common.Paging;
import online.aztrip.identity.UserType;
import online.aztrip.request.RequestDtos.*;
import online.aztrip.security.CurrentUser;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

public class TravelRequestControllers {
  private TravelRequestControllers() {}

  @RestController
  @RequestMapping("/api/v1/public/travel-requests")
  @RequiredArgsConstructor
  public static class Public {
    private final TravelRequestService service;

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Created create(@Valid @RequestBody CreateRequest r) {
      UUID user = CurrentUser.optional().filter(p -> p.type() == UserType.CUSTOMER).map(p -> p.userId()).orElse(null);
      return service.create(r, user);
    }

    @GetMapping("/{token}")
    public ResponseEntity<RequesterView> view(@PathVariable String token) {
      return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.viewByToken(token));
    }

    @PostMapping("/{token}/offers/{offerId}/select")
    public SelectResult select(@PathVariable String token, @PathVariable UUID offerId) {
      return service.selectByToken(token, offerId);
    }

    @PostMapping("/{token}/close")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void close(@PathVariable String token) {
      service.closeByToken(token);
    }
  }

  @RestController
  @RequestMapping("/api/v1/me/travel-requests")
  @RequiredArgsConstructor
  public static class Mine {
    private final TravelRequestService service;

    @GetMapping
    public PageResponse<MyRequestRow> list(@RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
      return service.forAccount(CurrentUser.userId(), Paging.of(page, size));
    }

    @GetMapping("/{id}")
    public RequesterView get(@PathVariable UUID id) {
      return service.viewForAccount(CurrentUser.userId(), id);
    }

    @PostMapping("/{id}/offers/{offerId}/select")
    public SelectResult select(@PathVariable UUID id, @PathVariable UUID offerId) {
      return service.selectForAccount(CurrentUser.userId(), id, offerId);
    }

    @PostMapping("/{id}/close")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void close(@PathVariable UUID id) {
      service.closeForAccount(CurrentUser.userId(), id);
    }
  }

  @RestController
  @RequestMapping("/api/v1/business/requests")
  @RequiredArgsConstructor
  public static class Business {
    private final TravelRequestService service;

    @GetMapping
    @PreAuthorize("hasAuthority('requests.view')")
    public PageResponse<CompanyRequestRow> list(@RequestParam(required = false) String state, @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
      return service.companyList(CurrentUser.companyId(), state, Paging.of(page, size));
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('requests.view')")
    public CompanyRequestView get(@PathVariable UUID id) {
      return service.companyView(CurrentUser.companyId(), id);
    }

    @PostMapping("/{id}/decline")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('requests.offer')")
    public void decline(@PathVariable UUID id) {
      service.decline(CurrentUser.companyId(), id);
    }

    @PutMapping("/{id}/offer")
    @PreAuthorize("hasAuthority('requests.offer')")
    public OfferView offer(@PathVariable UUID id, @Valid @RequestBody OfferRequest r) {
      return service.submitOffer(CurrentUser.approvedCompanyId(), id, r);
    }

    @DeleteMapping("/{id}/offer")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('requests.offer')")
    public void withdraw(@PathVariable UUID id) {
      service.withdrawOffer(CurrentUser.companyId(), id);
    }
  }

  @RestController
  @RequestMapping("/api/v1/admin/travel-requests")
  @RequiredArgsConstructor
  public static class Admin {
    private final TravelRequestService service;

    @GetMapping
    @PreAuthorize("hasAuthority('platform.requests.view')")
    public PageResponse<AdminRequestRow> list(@RequestParam(required = false) String status, @RequestParam(required = false) String q, @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
      return service.adminList(status, q, Paging.of(page, size));
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('platform.requests.view')")
    public RequesterView get(@PathVariable UUID id) {
      return service.adminView(id);
    }
  }
}
