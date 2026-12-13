package online.aztrip.identity;

import jakarta.validation.Valid;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import online.aztrip.common.PageResponse;
import online.aztrip.common.Paging;
import online.aztrip.identity.UserAdminService.AccountRow;
import online.aztrip.identity.UserAdminService.AccountUpdate;
import online.aztrip.identity.UserAdminService.NewPassword;
import online.aztrip.platform.PlatformDtos.StatusRequest;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/admin/users")
@RequiredArgsConstructor
public class AdminUserController {
  private static final String MANAGE = "hasAuthority('platform.users.view') and hasAuthority('platform.users.manage')";

  private final UserAdminService users;

  @GetMapping
  @PreAuthorize("hasAuthority('platform.users.view')")
  public PageResponse<AccountRow> list(
      @RequestParam(required = false) String q, @RequestParam(required = false) String type, @RequestParam(required = false) String status,
      @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
    return users.list(q, type, status, Paging.of(page, size));
  }

  @PutMapping("/{id}")
  @PreAuthorize(MANAGE)
  public AccountRow update(@PathVariable UUID id, @Valid @RequestBody AccountUpdate r) {
    return users.update(id, r);
  }

  @PostMapping("/{id}/password")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @PreAuthorize(MANAGE)
  public void password(@PathVariable UUID id, @Valid @RequestBody NewPassword r) {
    users.setPassword(id, r.password());
  }

  @PostMapping("/{id}/password-reset")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @PreAuthorize(MANAGE)
  public void passwordReset(@PathVariable UUID id) {
    users.sendPasswordReset(id);
  }

  @PostMapping("/{id}/verify-email")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @PreAuthorize(MANAGE)
  public void verifyEmail(@PathVariable UUID id) {
    users.verifyEmail(id);
  }

  @PutMapping("/{id}/status")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @PreAuthorize(MANAGE)
  public void status(@PathVariable UUID id, @Valid @RequestBody StatusRequest r) {
    users.setStatus(id, r.status());
  }

  @PostMapping("/{id}/logout")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @PreAuthorize(MANAGE)
  public void logout(@PathVariable UUID id) {
    users.endSessions(id);
  }

  @DeleteMapping("/{id}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @PreAuthorize(MANAGE)
  public void delete(@PathVariable UUID id) {
    users.delete(id);
  }
}
