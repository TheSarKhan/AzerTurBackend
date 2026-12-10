package online.aztrip.identity;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import online.aztrip.common.ClientInfo;
import online.aztrip.identity.AuthDtos.*;
import online.aztrip.security.CurrentUser;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/business/auth")
public class BusinessAuthController extends BaseAuthController {
  public BusinessAuthController(AuthService auth) {
    super(auth);
  }

  @Override
  protected UserType type() {
    return UserType.BUSINESS;
  }

  @PostMapping("/handoff")
  public AuthResponse handoff(@Valid @RequestBody TokenRequest r, HttpServletRequest req) {
    return auth.acceptHandoff(r.token(), ClientInfo.from(req));
  }

  @PostMapping("/accept-invite")
  public AuthResponse acceptInvite(@Valid @RequestBody AcceptInviteRequest r, HttpServletRequest req) {
    return auth.acceptInvite(UserType.BUSINESS, r, ClientInfo.from(req));
  }

  @PostMapping("/switch-company")
  public AuthResponse switchCompany(@RequestBody SwitchCompanyRequest r, HttpServletRequest req) {
    return auth.switchCompany(CurrentUser.userId(), r.companyId(), ClientInfo.from(req));
  }

  @PostMapping("/mfa/setup")
  public MfaSetupResponse mfaSetup() {
    return auth.mfaSetup(CurrentUser.userId());
  }

  @PostMapping("/mfa/enable")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void mfaEnable(@Valid @RequestBody MfaCodeRequest r) {
    auth.mfaEnable(CurrentUser.userId(), r.code());
  }

  @PostMapping("/mfa/disable")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void mfaDisable(@Valid @RequestBody MfaDisableRequest r) {
    auth.mfaDisable(CurrentUser.userId(), r.password(), r.code());
  }
}
