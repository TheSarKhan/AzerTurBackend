package online.aztrip.identity;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Past;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

public final class AuthDtos {
  private AuthDtos() {}

  public record RegisterRequest(
      @NotBlank @Email @Size(max = 254) String email,
      @NotBlank @Size(min = 8, max = 72) String password,
      @Size(max = 160) String fullName,
      @Size(max = 32) String phone) {}

  public record CheckEmailRequest(@NotBlank @Email @Size(max = 254) String email) {}

  public record GoogleLoginRequest(@NotBlank @Size(max = 4096) String credential) {}

  public record LoginRequest(
      @NotBlank @Email String email, @NotBlank @Size(max = 72) String password, String mfaCode, UUID companyId) {}

  public record RefreshRequest(@NotBlank String refreshToken) {}

  /** Exactly one is set: a customer session, or the code that opens the company panel. */
  public record SignInResponse(AuthResponse session, String handoff) {}

  public record TokenRequest(@NotBlank String token) {}

  public record ForgotPasswordRequest(@NotBlank @Email String email) {}

  public record ResetPasswordRequest(@NotBlank String token, @NotBlank @Size(min = 8, max = 72) String password) {}

  public record ChangePasswordRequest(
      @NotBlank String currentPassword, @NotBlank @Size(min = 8, max = 72) String newPassword) {}

  public record AcceptInviteRequest(
      @NotBlank String token, @NotBlank @Size(min = 8, max = 72) String password, @Size(max = 160) String fullName) {}

  public record SwitchCompanyRequest(UUID companyId) {}

  public record MfaCodeRequest(@NotBlank String code) {}

  public record MfaDisableRequest(@NotBlank String password, @NotBlank String code) {}

  public record MfaSetupResponse(String secret, String otpAuthUri) {}

  public record UpdateProfileRequest(@NotBlank @Size(max = 160) String fullName, @Size(max = 32) String phone, @Size(max = 5) String locale) {}

  /** What a customer edits on their profile page. The whole set is sent every time: a missing value clears the field. */
  public record CustomerDetailsRequest(
      @Size(max = 160) String fullName,
      @Size(max = 32) String phone,
      @Past(message = "Doğum tarixi keçmişdə olmalıdır") LocalDate birthDate,
      @Pattern(regexp = "MALE|FEMALE") String gender,
      @Size(max = 80) String country,
      @Size(max = 80) String city) {}

  public record UserInfo(
      UUID id, String email, String fullName, String phone, String type, String locale, boolean emailVerified, boolean mfaEnabled, UUID avatarFileId,
      LocalDate birthDate, String gender, String country, String city, boolean hasPassword, boolean googleLinked) {}

  public record CompanyInfo(UUID id, UUID memberId, String name, String slug, String status, String role) {}

  public record MeResponse(UserInfo user, CompanyInfo company, List<CompanyInfo> companies, List<String> permissions, boolean mfaEnrollmentRequired) {}

  public record AuthResponse(
      String accessToken,
      Instant accessTokenExpiresAt,
      String refreshToken,
      Instant refreshTokenExpiresAt,
      MeResponse me) {}
}
