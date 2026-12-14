package online.aztrip.identity;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.Map;
import online.aztrip.common.ClientInfo;
import online.aztrip.identity.AuthDtos.*;
import online.aztrip.security.CurrentUser;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

/** Endpoints shared by all three audiences; each subclass fixes the user type and URL prefix. */
public abstract class BaseAuthController {
  protected final AuthService auth;

  protected BaseAuthController(AuthService auth) {
    this.auth = auth;
  }

  protected abstract UserType type();

  @PostMapping("/login")
  public AuthResponse login(@Valid @RequestBody LoginRequest r, HttpServletRequest req) {
    return auth.login(type(), r, ClientInfo.from(req));
  }

  @PostMapping("/refresh")
  public AuthResponse refresh(@Valid @RequestBody RefreshRequest r, HttpServletRequest req) {
    return auth.refresh(type(), r.refreshToken(), ClientInfo.from(req));
  }

  @PostMapping("/logout")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void logout(@Valid @RequestBody RefreshRequest r) {
    auth.logout(r.refreshToken());
  }

  @PostMapping("/logout-all")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void logoutAll() {
    auth.logoutAll(CurrentUser.userId());
  }

  @PostMapping("/forgot-password")
  @ResponseStatus(HttpStatus.ACCEPTED)
  public Map<String, String> forgot(@Valid @RequestBody ForgotPasswordRequest r) {
    auth.forgotPassword(type(), r.email());
    return Map.of("status", "accepted");
  }

  /** For somebody who cannot sign in yet because the first confirmation letter was lost. */
  @PostMapping("/verification-email")
  @ResponseStatus(HttpStatus.ACCEPTED)
  public Map<String, String> verificationEmail(@Valid @RequestBody ForgotPasswordRequest r) {
    auth.resendVerificationTo(type(), r.email());
    return Map.of("status", "accepted");
  }

  @PostMapping("/reset-password")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void reset(@Valid @RequestBody ResetPasswordRequest r) {
    auth.resetPassword(r.token(), r.password());
  }

  @PostMapping("/verify-email")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void verify(@Valid @RequestBody TokenRequest r) {
    auth.verifyEmail(r.token());
  }

  @PostMapping("/resend-verification")
  @ResponseStatus(HttpStatus.ACCEPTED)
  public void resend() {
    auth.resendVerification(CurrentUser.userId());
  }

  @GetMapping("/me")
  public MeResponse me() {
    var p = CurrentUser.get();
    return auth.me(p.userId(), p.companyId());
  }

  @PutMapping("/profile")
  public MeResponse profile(@Valid @RequestBody UpdateProfileRequest r) {
    var p = CurrentUser.get();
    return auth.updateProfile(p.userId(), p.companyId(), r);
  }

  @PostMapping("/change-password")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void changePassword(@Valid @RequestBody ChangePasswordRequest r) {
    auth.changePassword(CurrentUser.userId(), r.currentPassword(), r.newPassword());
  }
}
