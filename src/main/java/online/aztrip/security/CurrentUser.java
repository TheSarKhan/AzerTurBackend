package online.aztrip.security;

import java.util.Optional;
import java.util.UUID;
import online.aztrip.common.ApiException;
import online.aztrip.identity.UserType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

/** Access to the authenticated caller. Tenant ids are always taken from here, never from request payloads. */
public final class CurrentUser {
  private CurrentUser() {}

  public static Optional<AuthPrincipal> optional() {
    Authentication a = SecurityContextHolder.getContext().getAuthentication();
    if (a != null && a.getPrincipal() instanceof AuthPrincipal p) return Optional.of(p);
    return Optional.empty();
  }

  public static AuthPrincipal get() {
    return optional().orElseThrow(() -> ApiException.unauthorized("UNAUTHENTICATED", "Giriş tələb olunur"));
  }

  public static UUID userId() {
    return get().userId();
  }

  public static UUID companyId() {
    AuthPrincipal p = get();
    if (p.type() != UserType.BUSINESS || p.companyId() == null)
      throw ApiException.forbidden("COMPANY_REQUIRED", "Şirkət hesabı tələb olunur");
    return p.companyId();
  }

  public static UUID memberId() {
    AuthPrincipal p = get();
    if (p.memberId() == null) throw ApiException.forbidden("COMPANY_REQUIRED", "Şirkət hesabı tələb olunur");
    return p.memberId();
  }

  /** Publishing and transactional actions need an approved, active company. */
  public static UUID approvedCompanyId() {
    UUID id = companyId();
    String status = get().companyStatus();
    if (!"APPROVED".equals(status))
      throw ApiException.forbidden("COMPANY_NOT_APPROVED", "Şirkət təsdiqlənməyib və ya dayandırılıb");
    return id;
  }

  public static boolean has(String authority) {
    Authentication a = SecurityContextHolder.getContext().getAuthentication();
    return a != null && a.getAuthorities().stream().anyMatch(g -> g.getAuthority().equals(authority));
  }
}
