package online.aztrip.identity;

import java.util.Objects;
import java.time.LocalDate;
import java.sql.Types;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import online.aztrip.audit.AuditService;
import online.aztrip.common.ApiException;
import online.aztrip.common.AppProperties;
import online.aztrip.common.ClientInfo;
import online.aztrip.common.Crypto;
import online.aztrip.common.Ids;
import online.aztrip.common.Text;
import online.aztrip.identity.AuthDtos.*;
import online.aztrip.notification.EmailService;
import online.aztrip.security.JwtService;
import online.aztrip.security.PrincipalLoader;
import online.aztrip.security.PrincipalSnapshot;
import online.aztrip.security.RateLimiter;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class AuthService {
  private final JdbcClient jdbc;
  private final PasswordEncoder encoder;
  private final JwtService jwt;
  private final AppProperties props;
  private final PrincipalLoader loader;
  private final EmailService email;
  private final AuditService audit;
  private final MfaService mfa;
  private final Crypto crypto;
  private final RateLimiter limiter;

  /** Valid bcrypt hash of a random value, compared when the account does not exist to keep timing uniform. */
  private String dummyHash;

  @jakarta.annotation.PostConstruct
  void init() {
    dummyHash = encoder.encode(Crypto.randomToken(12));
  }

  private record UserRow(
      UUID id, String email, String fullName, String phone, String passwordHash, UserType type, String status, String locale,
      Instant emailVerifiedAt, int failed, Instant lockedUntil, boolean mfaEnabled, String mfaSecretEnc) {}

  private static UserRow mapUser(ResultSet rs, int n) throws SQLException {
    var locked = rs.getTimestamp("locked_until");
    var verified = rs.getTimestamp("email_verified_at");
    return new UserRow(
        rs.getObject("id", UUID.class), rs.getString("email"), rs.getString("full_name"), rs.getString("phone"),
        rs.getString("password_hash"), UserType.valueOf(rs.getString("user_type")), rs.getString("status"), rs.getString("locale"),
        verified == null ? null : verified.toInstant(), rs.getInt("failed_login_attempts"),
        locked == null ? null : locked.toInstant(), rs.getBoolean("mfa_enabled"), rs.getString("mfa_secret_enc"));
  }

  private Optional<UserRow> findByEmail(String email, UserType type) {
    return jdbc.sql("SELECT * FROM users WHERE lower(email) = :e AND user_type = :t")
        .param("e", Text.email(email)).param("t", type.name()).query(AuthService::mapUser).optional();
  }

  /** An address belongs to one account of one kind, so this finds at most one. */
  private Optional<UserRow> findAnyByEmail(String email) {
    return jdbc.sql("SELECT * FROM users WHERE lower(email) = :e").param("e", Text.email(email)).query(AuthService::mapUser).optional();
  }

  private UserRow requireUser(UUID id) {
    return jdbc.sql("SELECT * FROM users WHERE id = :id").param("id", id).query(AuthService::mapUser).optional()
        .orElseThrow(() -> ApiException.notFound("USER_NOT_FOUND", "İstifadəçi tapılmadı"));
  }

  /** The marketplace has one sign-in window: a company account is handed over to the company panel. */
  @Transactional(noRollbackFor = ApiException.class)
  public SignInResponse signInAny(LoginRequest r, ClientInfo client) {
    boolean company = findAnyByEmail(r.email()).map(u -> u.type() == UserType.BUSINESS && u.passwordHash() != null).orElse(false);
    if (!company) return new SignInResponse(login(UserType.CUSTOMER, r, client), null);
    AuthResponse session = login(UserType.BUSINESS, r, client);
    logout(session.refreshToken()); // the session starts in the company panel, not here
    return new SignInResponse(null, createHandoff(session.me().user().id(), session.me().company().id()));
  }

  private static boolean isLocked(UserRow u) {
    return u.lockedUntil() != null && u.lockedUntil().isAfter(Instant.now());
  }

  private String createHandoff(UUID userId, UUID companyId) {
    String token = Crypto.randomToken(32);
    jdbc.sql("INSERT INTO user_tokens (id, user_id, kind, token_hash, payload, expires_at) VALUES (:id, :u, 'HANDOFF', :h, :p, :exp)")
        .param("id", Ids.next()).param("u", userId).param("h", Crypto.sha256(token)).param("p", companyId.toString())
        .param("exp", java.sql.Timestamp.from(Instant.now().plus(Duration.ofSeconds(60)))).update();
    return token;
  }

  /** Turns a handoff code into a company session. It works once. */
  @Transactional
  public AuthResponse acceptHandoff(String token, ClientInfo client) {
    record Row(UUID id, UUID userId, UUID companyId) {}
    Row row = jdbc.sql("SELECT id, user_id, payload FROM user_tokens WHERE token_hash = :h AND kind = 'HANDOFF' AND used_at IS NULL AND expires_at > now() FOR UPDATE")
        .param("h", Crypto.sha256(token)).query((rs, n) -> new Row(rs.getObject("id", UUID.class), rs.getObject("user_id", UUID.class), UUID.fromString(rs.getString("payload"))))
        .optional().orElseThrow(() -> ApiException.badRequest("INVALID_TOKEN", "Keçid etibarsızdır və ya müddəti bitib"));
    jdbc.sql("UPDATE user_tokens SET used_at = now() WHERE id = :id").param("id", row.id()).update();
    UserRow u = requireUser(row.userId());
    if ("DISABLED".equals(u.status())) throw ApiException.unauthorized("ACCOUNT_DISABLED", "Hesab deaktiv edilib");
    CompanyInfo company = companiesOf(u.id()).stream().filter(c -> c.id().equals(row.companyId())).findFirst()
        .orElseThrow(() -> ApiException.forbidden("COMPANY_NOT_ALLOWED", "Bu şirkətə giriş icazəsi yoxdur"));
    return issue(u, company.id(), company.memberId(), Ids.next(), client);
  }

  /**
   * Signs in with an already verified Google identity. A company person goes on to the company panel, somebody new becomes a
   * customer, and the admin panel is not reachable this way.
   */
  @Transactional
  public SignInResponse signInWithGoogle(GoogleTokenVerifier.GoogleIdentity g, ClientInfo client) {
    Optional<UserRow> found = jdbc.sql("SELECT * FROM users WHERE google_sub = :s").param("s", g.subject()).query(AuthService::mapUser).optional();
    boolean linked = found.isPresent();
    if (!linked) {
      found = findAnyByEmail(g.email());
      if (found.isPresent() && !g.authoritative())
        throw ApiException.conflict("PASSWORD_REQUIRED", "Bu e-poçtla hesab var, parolla daxil olun");
    }
    if (found.isEmpty()) {
      String name = g.name() == null ? "" : g.name().trim();
      UUID id = createUser(g.email(), name.length() > 160 ? name.substring(0, 160) : name, null, null, UserType.CUSTOMER, "ACTIVE");
      linkGoogle(id, g.subject());
      audit.log("auth.register", "USER", id, null, "CUSTOMER");
      return new SignInResponse(googleSession(id, client), null);
    }
    UserRow u = found.get();
    if (u.type() == UserType.ADMIN)
      throw ApiException.conflict("ADMIN_ACCOUNT", "Bu e-poçt admin hesabına aiddir. Admin panelindən parolla daxil olun");
    if ("DISABLED".equals(u.status())) throw ApiException.unauthorized("ACCOUNT_DISABLED", "Hesab deaktiv edilib");
    List<CompanyInfo> companies = List.of();
    if (u.type() == UserType.BUSINESS) {
      if (u.mfaEnabled()) throw ApiException.conflict("PASSWORD_REQUIRED", "Bu hesabda iki mərhələli doğrulama var, parolla daxil olun");
      companies = companiesOf(u.id());
      if (companies.isEmpty()) throw ApiException.forbidden("NO_COMPANY", "Bu hesab heç bir şirkətə bağlı deyil. Dəvət aldınızsa, məktubdakı keçidlə aktivləşdirin");
    }
    if (!linked) {
      // Nobody ever proved they own this address, so a password set earlier may be a stranger's: drop it and its sessions.
      if (awaitsConfirmation(u)) {
        jdbc.sql("UPDATE users SET password_hash = NULL WHERE id = :id").param("id", u.id()).update();
        logoutAll(u.id());
      }
      linkGoogle(u.id(), g.subject());
    }
    if (u.type() == UserType.CUSTOMER) return new SignInResponse(googleSession(u.id(), client), null);
    jdbc.sql("UPDATE users SET failed_login_attempts = 0, locked_until = NULL, last_login_at = now() WHERE id = :id").param("id", u.id()).update();
    audit.log("auth.login", "USER", u.id(), companies.get(0).id(), "GOOGLE");
    return new SignInResponse(null, createHandoff(u.id(), companies.get(0).id()));
  }

  private AuthResponse googleSession(UUID id, ClientInfo client) {
    jdbc.sql("UPDATE users SET failed_login_attempts = 0, locked_until = NULL, last_login_at = now() WHERE id = :id").param("id", id).update();
    audit.log("auth.login", "USER", id, null, "GOOGLE");
    return issue(requireUser(id), null, null, Ids.next(), client);
  }

  private void linkGoogle(UUID userId, String subject) {
    jdbc.sql("UPDATE users SET google_sub = :s, email_verified_at = COALESCE(email_verified_at, now()), updated_at = now() WHERE id = :id")
        .param("s", subject).param("id", userId).update();
  }

  private static final java.util.regex.Pattern PERSON_NAME = java.util.regex.Pattern.compile("[\\p{L}\\p{M}][\\p{L}\\p{M} .'’\\-]*");

  public static void validateName(String name) {
    if (name != null && !name.isBlank() && !PERSON_NAME.matcher(name.trim()).matches())
      throw ApiException.invalid("fullName", "INVALID_NAME", "Ad yalnız hərflərdən ibarət olmalıdır");
  }

  /** Adds Google sign-in to the account the customer is already in. */
  @Transactional
  public MeResponse connectGoogle(UUID userId, GoogleTokenVerifier.GoogleIdentity g) {
    boolean taken = jdbc.sql("SELECT EXISTS (SELECT 1 FROM users WHERE (google_sub = :s OR lower(email) = :e) AND id <> :u)")
        .param("s", g.subject()).param("e", Text.email(g.email())).param("u", userId).query(Boolean.class).single();
    if (taken) throw ApiException.conflict("GOOGLE_TAKEN", "Bu Google hesabı başqa hesaba aiddir");
    jdbc.sql("UPDATE users SET google_sub = :s, updated_at = now() WHERE id = :id").param("s", g.subject()).param("id", userId).update();
    audit.log("auth.google_connected", "USER", userId, null, null);
    return me(userId, null);
  }

  @Transactional
  public MeResponse disconnectGoogle(UUID userId) {
    if (requireUser(userId).passwordHash() == null)
      throw ApiException.conflict("PASSWORD_REQUIRED", "Əvvəlcə parol təyin edin, yoxsa hesaba girə bilməzsiniz");
    jdbc.sql("UPDATE users SET google_sub = NULL, updated_at = now() WHERE id = :id").param("id", userId).update();
    audit.log("auth.google_disconnected", "USER", userId, null, null);
    return me(userId, null);
  }

  public static void validatePassword(String password) {
    boolean letter = password.chars().anyMatch(Character::isLetter);
    boolean digit = password.chars().anyMatch(Character::isDigit);
    if (password.length() < 8 || !letter || !digit)
      throw ApiException.invalid("password", "WEAK_PASSWORD", "Parol ən azı 8 simvol olmalı, həm hərf, həm rəqəm ehtiva etməlidir");
    if (password.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 72)
      throw ApiException.invalid("password", "WEAK_PASSWORD", "Parol çox uzundur");
  }

  /** Creates a user row. Callers decide the status and which follow-up (tokens, membership) is needed. */
  @Transactional
  public UUID createUser(String emailValue, String fullName, String phone, String password, UserType type, String status) {
    String e = Text.email(emailValue);
    Optional<UserRow> existing = findAnyByEmail(e);
    if (existing.isPresent())
      throw ApiException.conflict("EMAIL_TAKEN", "Bu e-poçt ünvanı ilə artıq " + kind(existing.get().type()) + " hesabı var");
    if (password != null) validatePassword(password);
    UUID id = Ids.next();
    jdbc.sql(
            """
            INSERT INTO users (id, email, phone, password_hash, full_name, user_type, status, password_changed_at)
            VALUES (:id, :email, :phone, :hash, :name, :type, :status, :changed)
            """)
        .param("id", id).param("email", e).param("phone", Text.phone(phone))
        .param("hash", password == null ? null : encoder.encode(password)).param("changed", password == null ? null : java.sql.Timestamp.from(Instant.now()))
        .param("name", fullName.trim()).param("type", type.name()).param("status", status)
        .update();
    return id;
  }

  /**
   * The answer is the same whether or not the address is taken, so it cannot be used to find out who has an account. Nobody is
   * signed in: the account starts working once the link in the letter is opened.
   */
  @Transactional
  public void registerCustomer(RegisterRequest r) {
    // sign-up asks only for e-mail and password; the name is filled in later on the profile
    String name = r.fullName() == null ? "" : r.fullName().trim();
    validateName(name);
    validatePassword(r.password());
    Optional<UserRow> found = findAnyByEmail(r.email());
    if (found.isEmpty()) {
      UUID id = createUser(r.email(), name, r.phone(), r.password(), UserType.CUSTOMER, "ACTIVE");
      sendVerification(id, UserType.CUSTOMER, Text.email(r.email()));
      audit.log("auth.register", "USER", id, null, "CUSTOMER");
    } else if (found.get().type() == UserType.CUSTOMER && neverUsed(found.get().id())) {
      // signed up before and never confirmed: the newest attempt counts and the older links stop working
      jdbc.sql("UPDATE users SET password_hash = :h, password_changed_at = now(), failed_login_attempts = 0, locked_until = NULL WHERE id = :id")
          .param("h", encoder.encode(r.password())).param("id", found.get().id()).update();
      sendVerification(found.get().id(), UserType.CUSTOMER, found.get().email());
    } else {
      notifyExisting(UserType.CUSTOMER, r.email(), r.password());
    }
  }

  private boolean neverUsed(UUID userId) {
    return jdbc.sql("SELECT email_verified_at IS NULL AND last_login_at IS NULL AND google_sub IS NULL AND status <> 'DISABLED' FROM users WHERE id = :id")
        .param("id", userId).query(Boolean.class).single();
  }

  /** Someone filled in a public form with an address that already has an account: only its owner is told. */
  @Transactional
  public void notifyExisting(UserType wanted, String emailValue, String password) {
    encoder.encode(password); // takes as long as creating an account would
    findAnyByEmail(emailValue).ifPresent(u -> {
      boolean same = u.type() == wanted;
      if (same && u.emailVerifiedAt() == null) sendVerification(u.id(), u.type(), u.email());
      email.queue(u.email(), "AzTrip: bu e-poçtla hesabınız artıq var",
          "Salam,\n\nBu e-poçt ünvanı ilə yenidən qeydiyyatdan keçməyə cəhd edildi, amma onunla artıq " + kind(u.type()) + " hesabı var."
              + (same ? "" : " Bir e-poçtla yalnız bir növ hesab ola bilər, " + kind(wanted) + " hesabı üçün başqa e-poçt yazın.")
              + "\nParolu unutmusunuzsa, buradan yeniləyin:\n" + baseUrl(u.type()) + "/forgot-password\n\nBu sorğunu siz etməmisinizsə, məktuba məhəl qoymayın.");
    });
  }

  private static String kind(UserType type) {
    return switch (type) {
      case CUSTOMER -> "müştəri";
      case BUSINESS -> "şirkət";
      case ADMIN -> "admin";
    };
  }

  public boolean isTaken(String emailValue) {
    return findAnyByEmail(emailValue).isPresent();
  }

  /** Sends the confirmation letter again. Silent about whether there is such an account. */
  @Transactional
  public void resendVerificationTo(String emailValue) {
    findAnyByEmail(emailValue).filter(u -> u.emailVerifiedAt() == null && !"DISABLED".equals(u.status()) && u.passwordHash() != null)
        .ifPresent(u -> sendVerification(u.id(), u.type(), u.email()));
  }

  /** Booking and travel requests are only open to a confirmed address. */
  public void requireVerifiedEmail(UUID userId) {
    if (requireUser(userId).emailVerifiedAt() == null)
      throw ApiException.forbidden("EMAIL_NOT_VERIFIED", "Davam etmək üçün e-poçtunuzu təsdiqləyin");
  }

  /**
   * A password typed into a public form does not open the account until the address is confirmed. A company the admins have
   * already approved has been checked by a person, so its people are let in.
   */
  private boolean awaitsConfirmation(UserRow u) {
    if (u.type() == UserType.ADMIN || u.emailVerifiedAt() != null) return false;
    return u.type() == UserType.CUSTOMER
        || companiesOf(u.id()).stream().noneMatch(c -> "APPROVED".equals(c.status()) || "SUSPENDED".equals(c.status()));
  }

  public void sendVerification(UUID userId, UserType type, String to) {
    String token = Crypto.randomToken(32);
    jdbc.sql("UPDATE user_tokens SET used_at = now() WHERE user_id = :u AND kind = 'EMAIL_VERIFY' AND used_at IS NULL").param("u", userId).update();
    jdbc.sql("INSERT INTO user_tokens (id, user_id, kind, token_hash, expires_at) VALUES (:id, :u, 'EMAIL_VERIFY', :h, :exp)")
        .param("id", Ids.next()).param("u", userId).param("h", Crypto.sha256(token))
        .param("exp", java.sql.Timestamp.from(Instant.now().plus(Duration.ofDays(2)))).update();
    email.queue(to, "AzTrip: e-poçtunuzu təsdiqləyin",
        "Salam,\n\nE-poçt ünvanınızı təsdiqləmək üçün keçidə daxil olun:\n" + baseUrl(type) + "/auth/verify-email?token=" + token
            + "\n\nKeçid 48 saat etibarlıdır. Bu sorğunu siz etməmisinizsə, məktuba məhəl qoymayın.");
  }

  private String baseUrl(UserType type) {
    return switch (type) {
      case CUSTOMER -> props.getUrls().getMarketplace();
      case BUSINESS -> props.getUrls().getBusiness();
      case ADMIN -> props.getUrls().getAdmin();
    };
  }

  @Transactional
  public void verifyEmail(String token) {
    var row = jdbc.sql("SELECT id, user_id FROM user_tokens WHERE token_hash = :h AND kind = 'EMAIL_VERIFY' AND used_at IS NULL AND expires_at > now()")
        .param("h", Crypto.sha256(token)).query((rs, n) -> new UUID[] {rs.getObject("id", UUID.class), rs.getObject("user_id", UUID.class)}).optional()
        .orElseThrow(() -> ApiException.badRequest("INVALID_TOKEN", "Keçid etibarsızdır və ya müddəti bitib"));
    jdbc.sql("UPDATE user_tokens SET used_at = now() WHERE id = :id").param("id", row[0]).update();
    jdbc.sql("UPDATE users SET email_verified_at = COALESCE(email_verified_at, now()), status = CASE WHEN status = 'PENDING_VERIFICATION' THEN 'ACTIVE' ELSE status END, updated_at = now() WHERE id = :id")
        .param("id", row[1]).update();
    audit.log("auth.email_verified", "USER", row[1], null, null);
  }

  @Transactional
  public void resendVerification(UUID userId) {
    UserRow u = requireUser(userId);
    if (u.emailVerifiedAt() != null) return;
    sendVerification(u.id(), u.type(), u.email());
  }

  @Transactional(noRollbackFor = ApiException.class)
  public AuthResponse login(UserType type, LoginRequest r, ClientInfo client) {
    Optional<UserRow> found = findByEmail(r.email(), type);
    if (found.isEmpty()) {
      encoder.matches(r.password(), dummyHash);
      lockUnknown(type, r.email());
      throw badCredentials();
    }
    UserRow u = found.get();
    if (u.lockedUntil() != null && u.lockedUntil().isAfter(Instant.now()))
      throw locked();
    // an unconfirmed account answers like a wrong password, otherwise sign-up followed by sign-in would tell whether the address was taken
    if (u.passwordHash() == null || !encoder.matches(r.password(), u.passwordHash()) || awaitsConfirmation(u)) {
      registerFailure(u);
      throw badCredentials();
    }
    if ("DISABLED".equals(u.status())) throw ApiException.unauthorized("ACCOUNT_DISABLED", "Hesab deaktiv edilib");
    if (u.mfaEnabled()) {
      if (r.mfaCode() == null || r.mfaCode().isBlank()) throw ApiException.unauthorized("MFA_REQUIRED", "İki mərhələli doğrulama kodu tələb olunur");
      if (!mfa.verify(crypto.decrypt(u.mfaSecretEnc()), r.mfaCode().trim())) {
        registerFailure(u);
        throw ApiException.unauthorized("INVALID_MFA", "Doğrulama kodu yanlışdır");
      }
    }
    jdbc.sql("UPDATE users SET failed_login_attempts = 0, locked_until = NULL, last_login_at = now() WHERE id = :id").param("id", u.id()).update();
    AuthResponse response = switch (type) {
      case CUSTOMER -> issue(u, null, null, Ids.next(), client);
      case BUSINESS -> {
        List<CompanyInfo> companies = companiesOf(u.id());
        if (companies.isEmpty()) throw ApiException.forbidden("NO_COMPANY", "Bu hesab heç bir şirkətə bağlı deyil");
        CompanyInfo chosen = r.companyId() == null ? companies.get(0)
            : companies.stream().filter(c -> c.id().equals(r.companyId())).findFirst()
                .orElseThrow(() -> ApiException.forbidden("COMPANY_NOT_ALLOWED", "Bu şirkətə giriş icazəsi yoxdur"));
        yield issue(u, chosen.id(), chosen.memberId(), Ids.next(), client);
      }
      case ADMIN -> {
        jdbc.sql("SELECT 1 FROM platform_admins WHERE user_id = :u AND status = 'ACTIVE'").param("u", u.id()).query(Integer.class).optional()
            .orElseThrow(() -> ApiException.forbidden("NOT_ADMIN", "Admin icazəsi yoxdur"));
        yield issue(u, null, null, Ids.next(), client);
      }
    };
    audit.log("auth.login", "USER", u.id(), response.me().company() == null ? null : response.me().company().id(), type.name());
    return response;
  }

  private static ApiException badCredentials() {
    return ApiException.unauthorized("INVALID_CREDENTIALS", "E-poçt və ya parol yanlışdır. Yeni qeydiyyatdan keçmisinizsə, əvvəlcə e-poçtunuzu təsdiqləyin");
  }

  private static ApiException locked() {
    return ApiException.unauthorized("ACCOUNT_LOCKED", "Hesab müvəqqəti bloklanıb, bir az sonra yenidən cəhd edin");
  }

  /** An address without an account "locks" after as many tries as a real one, so the lock does not give accounts away. */
  private void lockUnknown(UserType type, String emailValue) {
    try {
      limiter.check("ghost:" + type + ":" + Crypto.sha256(Text.email(emailValue)), props.getSecurity().getMaxFailedLogins(),
          Duration.ofMinutes(props.getSecurity().getLockoutMinutes()));
    } catch (ApiException e) {
      throw locked();
    }
  }

  private void registerFailure(UserRow u) {
    int failed = u.failed() + 1;
    boolean lock = failed >= props.getSecurity().getMaxFailedLogins();
    jdbc.sql("UPDATE users SET failed_login_attempts = :f, locked_until = :l WHERE id = :id")
        .param("f", lock ? 0 : failed)
        .param("l", lock ? java.sql.Timestamp.from(Instant.now().plus(Duration.ofMinutes(props.getSecurity().getLockoutMinutes()))) : null)
        .param("id", u.id()).update();
    audit.logIndependent(lock ? "auth.locked" : "auth.login_failed", "USER", u.id(), null, null, u.id());
  }

  List<CompanyInfo> companiesOf(UUID userId) {
    return jdbc.sql(
            """
            SELECT c.id, m.id AS member_id, c.brand_name, c.slug, c.status, r.code AS role
            FROM company_members m
            JOIN companies c ON c.id = m.company_id AND c.status <> 'DEACTIVATED'
            JOIN roles r ON r.id = m.role_id
            WHERE m.user_id = :u AND m.status = 'ACTIVE'
            ORDER BY m.joined_at NULLS LAST, m.created_at
            """)
        .param("u", userId)
        .query((rs, n) -> new CompanyInfo(rs.getObject("id", UUID.class), rs.getObject("member_id", UUID.class), rs.getString("brand_name"),
            rs.getString("slug"), rs.getString("status"), rs.getString("role")))
        .list();
  }

  private AuthResponse issue(UserRow u, UUID companyId, UUID memberId, UUID familyId, ClientInfo client) {
    String refresh = Crypto.randomToken(48);
    Instant refreshExp = Instant.now().plus(Duration.ofDays(props.getSecurity().getRefreshTokenDays()));
    jdbc.sql(
            """
            INSERT INTO refresh_tokens (id, user_id, family_id, token_hash, company_id, member_id, expires_at, ip, user_agent)
            VALUES (:id, :u, :f, :h, :c, :m, :exp, :ip, :ua)
            """)
        .param("id", Ids.next()).param("u", u.id()).param("f", familyId).param("h", Crypto.sha256(refresh))
        .param("c", companyId).param("m", memberId).param("exp", java.sql.Timestamp.from(refreshExp))
        .param("ip", client == null ? null : client.ip()).param("ua", client == null ? null : client.userAgent()).update();
    JwtService.Issued access = jwt.issue(u.id(), u.type(), companyId, memberId, familyId);
    return new AuthResponse(access.token(), access.expiresAt(), refresh, refreshExp, me(u, companyId));
  }

  private MeResponse me(UserRow u, UUID companyId) {
    List<CompanyInfo> companies = u.type() == UserType.BUSINESS ? companiesOf(u.id()) : List.of();
    CompanyInfo current = companyId == null ? null : companies.stream().filter(c -> c.id().equals(companyId)).findFirst().orElse(null);
    List<String> permissions = new ArrayList<>();
    if (u.type() == UserType.BUSINESS && current != null) {
      loader.fresh(u.id(), u.type(), current.id(), current.memberId()).ifPresent(s -> permissions.addAll(s.permissions()));
    } else if (u.type() == UserType.ADMIN) {
      loader.fresh(u.id(), u.type(), null, null).ifPresent(s -> permissions.addAll(s.permissions()));
    }
    permissions.sort(Comparator.naturalOrder());
    boolean enrollment = u.type() == UserType.ADMIN && props.getSecurity().isAdminMfaRequired() && !u.mfaEnabled();
    return new MeResponse(userInfo(u), current, companies, permissions, enrollment);
  }

  private UserInfo userInfo(UserRow u) {
    UUID avatar = avatarOf(u.id());
    return jdbc.sql("SELECT birth_date, gender, country, city, google_sub FROM users WHERE id = :u").param("u", u.id())
        .query((rs, n) -> new UserInfo(u.id(), u.email(), u.fullName(), u.phone(), u.type().name(), u.locale(), u.emailVerifiedAt() != null, u.mfaEnabled(), avatar,
            rs.getObject("birth_date", LocalDate.class), rs.getString("gender"), rs.getString("country"), rs.getString("city"),
            u.passwordHash() != null, rs.getString("google_sub") != null))
        .single();
  }

  @Transactional
  public MeResponse updateDetails(UUID userId, CustomerDetailsRequest r) {
    validateName(r.fullName());
    if (r.birthDate() != null && r.birthDate().getYear() < 1900)
      throw ApiException.invalid("birthDate", "INVALID_DATE", "Doğum tarixi düzgün deyil");
    jdbc.sql("UPDATE users SET full_name = :n, phone = :p, birth_date = :b, gender = :g, country = :co, city = :ci, updated_at = now() WHERE id = :id")
        .param("n", Objects.requireNonNullElse(r.fullName(), "").trim()).param("p", Text.phone(r.phone()))
        .param("b", r.birthDate(), Types.DATE).param("g", r.gender(), Types.VARCHAR)
        .param("co", blankToNull(r.country()), Types.VARCHAR).param("ci", blankToNull(r.city()), Types.VARCHAR)
        .param("id", userId).update();
    return me(userId, null);
  }

  private static String blankToNull(String value) {
    return value == null || value.isBlank() ? null : value.trim();
  }

  private UUID avatarOf(UUID userId) {
    return jdbc.sql("SELECT avatar_file_id FROM users WHERE id = :u AND avatar_file_id IS NOT NULL")
        .param("u", userId).query(UUID.class).optional().orElse(null);
  }

  public boolean hasEverHadAvatar(UUID userId) {
    return jdbc.sql("SELECT EXISTS (SELECT 1 FROM file_assets WHERE uploader_user_id = :u AND purpose = 'AVATAR')")
        .param("u", userId).query(Boolean.class).single();
  }

  /** Sets or, with {@code null}, removes the profile photo; the previous picture stops being served. */
  @Transactional
  public MeResponse setAvatar(UUID userId, UUID fileId) {
    UUID old = avatarOf(userId);
    jdbc.sql("UPDATE users SET avatar_file_id = CAST(:f AS uuid), updated_at = now() WHERE id = :u")
        .param("f", fileId == null ? null : fileId.toString()).param("u", userId).update();
    if (old != null)
      jdbc.sql("UPDATE file_assets SET deleted_at = now() WHERE id = :id AND uploader_user_id = :u").param("id", old).param("u", userId).update();
    return me(userId, null);
  }

  @Transactional(readOnly = true)
  public MeResponse me(UUID userId, UUID companyId) {
    return me(requireUser(userId), companyId);
  }

  @Transactional(noRollbackFor = ApiException.class)
  public AuthResponse refresh(UserType type, String token, ClientInfo client) {
    record Row(UUID id, UUID userId, UUID familyId, UUID companyId, UUID memberId, Instant expires, Instant used, Instant revoked) {}
    Row row = jdbc.sql("SELECT * FROM refresh_tokens WHERE token_hash = :h FOR UPDATE").param("h", Crypto.sha256(token))
        .query((rs, n) -> new Row(rs.getObject("id", UUID.class), rs.getObject("user_id", UUID.class), rs.getObject("family_id", UUID.class),
            rs.getObject("company_id", UUID.class), rs.getObject("member_id", UUID.class), rs.getTimestamp("expires_at").toInstant(),
            rs.getTimestamp("used_at") == null ? null : rs.getTimestamp("used_at").toInstant(),
            rs.getTimestamp("revoked_at") == null ? null : rs.getTimestamp("revoked_at").toInstant()))
        .optional().orElseThrow(() -> ApiException.unauthorized("INVALID_REFRESH_TOKEN", "Sessiya etibarsızdır"));
    if (row.used() != null || row.revoked() != null) {
      // A rotated token presented again means it leaked: end the whole session family.
      jdbc.sql("UPDATE refresh_tokens SET revoked_at = now() WHERE family_id = :f AND revoked_at IS NULL").param("f", row.familyId()).update();
      audit.logIndependent("auth.refresh_reuse", "USER", row.userId(), row.companyId(), null, row.userId());
      throw ApiException.unauthorized("INVALID_REFRESH_TOKEN", "Sessiya etibarsızdır");
    }
    if (row.expires().isBefore(Instant.now())) throw ApiException.unauthorized("INVALID_REFRESH_TOKEN", "Sessiya müddəti bitib");
    UserRow u = requireUser(row.userId());
    if (u.type() != type || "DISABLED".equals(u.status())) throw ApiException.unauthorized("INVALID_REFRESH_TOKEN", "Sessiya etibarsızdır");
    if (loader.fresh(u.id(), u.type(), row.companyId(), row.memberId()).isEmpty())
      throw ApiException.unauthorized("INVALID_REFRESH_TOKEN", "Sessiya etibarsızdır");
    jdbc.sql("UPDATE refresh_tokens SET used_at = now() WHERE id = :id").param("id", row.id()).update();
    return issue(u, row.companyId(), row.memberId(), row.familyId(), client);
  }

  /** Opens a session right after registration or invitation, without a password round trip. */
  @Transactional
  public AuthResponse startSession(UUID userId, UUID companyId, UUID memberId, ClientInfo client) {
    return issue(requireUser(userId), companyId, memberId, Ids.next(), client);
  }

  @Transactional
  public AuthResponse switchCompany(UUID userId, UUID companyId, ClientInfo client) {
    UserRow u = requireUser(userId);
    CompanyInfo target = companiesOf(userId).stream().filter(c -> c.id().equals(companyId)).findFirst()
        .orElseThrow(() -> ApiException.forbidden("COMPANY_NOT_ALLOWED", "Bu şirkətə giriş icazəsi yoxdur"));
    return issue(u, target.id(), target.memberId(), Ids.next(), client);
  }

  @Transactional
  public void logout(String refreshToken) {
    jdbc.sql(
            "UPDATE refresh_tokens SET revoked_at = now() WHERE family_id = (SELECT family_id FROM refresh_tokens WHERE token_hash = :h) AND revoked_at IS NULL")
        .param("h", Crypto.sha256(refreshToken)).update();
  }

  @Transactional
  public void logoutAll(UUID userId) {
    jdbc.sql("UPDATE refresh_tokens SET revoked_at = now() WHERE user_id = :u AND revoked_at IS NULL").param("u", userId).update();
    loader.evictUser(userId);
  }

  /** A password reset link works once and only for this long. */
  static final Duration RESET_LINK_LIFETIME = Duration.ofMinutes(15);

  /**
   * Whichever window it is asked from, the letter goes to the owner of the address and leads to the panel of their own account.
   * An address has one account, so staying silent because it is of another kind would only leave the owner waiting for nothing.
   */
  @Transactional
  public void forgotPassword(String emailValue) {
    findAnyByEmail(emailValue).filter(u -> !"DISABLED".equals(u.status())).ifPresent(u -> {
      String token = Crypto.randomToken(32);
      jdbc.sql("INSERT INTO user_tokens (id, user_id, kind, token_hash, expires_at) VALUES (:id, :u, 'PASSWORD_RESET', :h, :exp)")
          .param("id", Ids.next()).param("u", u.id()).param("h", Crypto.sha256(token))
          .param("exp", java.sql.Timestamp.from(Instant.now().plus(RESET_LINK_LIFETIME))).update();
      email.queue(u.email(), "AzTrip: parolun bərpası",
          "Salam,\n\nParolu yeniləmək üçün keçidə daxil olun:\n" + baseUrl(u.type()) + "/auth/reset-password?token=" + token
              + "\n\nKeçid " + RESET_LINK_LIFETIME.toMinutes() + " dəqiqə etibarlıdır və yalnız bir dəfə istifadə oluna bilər. Bu sorğunu siz etməmisinizsə, məktuba məhəl qoymayın.");
      audit.log("auth.password_reset_requested", "USER", u.id(), null, null);
    });
  }

  @Transactional
  public void resetPassword(String token, String newPassword) {
    validatePassword(newPassword);
    var row = jdbc.sql("SELECT id, user_id FROM user_tokens WHERE token_hash = :h AND kind = 'PASSWORD_RESET' AND used_at IS NULL AND expires_at > now() FOR UPDATE")
        .param("h", Crypto.sha256(token)).query((rs, n) -> new UUID[] {rs.getObject("id", UUID.class), rs.getObject("user_id", UUID.class)}).optional()
        .orElseThrow(() -> ApiException.badRequest("INVALID_TOKEN", "Keçid etibarsızdır və ya müddəti bitib"));
    jdbc.sql("UPDATE user_tokens SET used_at = now() WHERE id = :id").param("id", row[0]).update();
    jdbc.sql("UPDATE users SET password_hash = :h, password_changed_at = now(), failed_login_attempts = 0, locked_until = NULL, email_verified_at = COALESCE(email_verified_at, now()), updated_at = now() WHERE id = :id")
        .param("h", encoder.encode(newPassword)).param("id", row[1]).update();
    logoutAll(row[1]);
    audit.log("auth.password_reset", "USER", row[1], null, null);
  }

  @Transactional
  public void changePassword(UUID userId, String current, String next) {
    UserRow u = requireUser(userId);
    if (u.passwordHash() == null || !encoder.matches(current, u.passwordHash()))
      throw ApiException.invalid("currentPassword", "INVALID_CREDENTIALS", "Cari parol yanlışdır");
    validatePassword(next);
    jdbc.sql("UPDATE users SET password_hash = :h, password_changed_at = now(), updated_at = now() WHERE id = :id")
        .param("h", encoder.encode(next)).param("id", userId).update();
    logoutAll(userId);
    audit.log("auth.password_changed", "USER", userId, null, null);
  }

  @Transactional
  public MeResponse updateProfile(UUID userId, UUID companyId, UpdateProfileRequest r) {
    validateName(r.fullName());
    jdbc.sql("UPDATE users SET full_name = :n, phone = :p, locale = COALESCE(:l, locale), updated_at = now() WHERE id = :id")
        .param("n", r.fullName().trim()).param("p", Text.phone(r.phone())).param("l", r.locale()).param("id", userId).update();
    return me(userId, companyId);
  }

  /** Completes an invitation: sets the password, activates the account and the membership. */
  @Transactional
  public AuthResponse acceptInvite(UserType type, AcceptInviteRequest r, ClientInfo client) {
    validatePassword(r.password());
    record Row(UUID id, UUID userId, String payload) {}
    Row row = jdbc.sql("SELECT id, user_id, payload FROM user_tokens WHERE token_hash = :h AND kind = 'INVITE' AND used_at IS NULL AND expires_at > now() FOR UPDATE")
        .param("h", Crypto.sha256(r.token())).query((rs, n) -> new Row(rs.getObject("id", UUID.class), rs.getObject("user_id", UUID.class), rs.getString("payload")))
        .optional().orElseThrow(() -> ApiException.badRequest("INVALID_TOKEN", "Dəvət etibarsızdır və ya müddəti bitib"));
    UserRow u = requireUser(row.userId());
    if (u.type() != type) throw ApiException.badRequest("INVALID_TOKEN", "Dəvət etibarsızdır və ya müddəti bitib");
    jdbc.sql("UPDATE user_tokens SET used_at = now() WHERE id = :id").param("id", row.id()).update();
    jdbc.sql("UPDATE users SET password_hash = :h, full_name = COALESCE(:n, full_name), status = 'ACTIVE', email_verified_at = COALESCE(email_verified_at, now()), password_changed_at = now(), updated_at = now() WHERE id = :id")
        .param("h", encoder.encode(r.password())).param("n", Text.blankToNull(r.fullName())).param("id", u.id()).update();
    if (type == UserType.BUSINESS) {
      jdbc.sql("UPDATE company_members SET status = 'ACTIVE', joined_at = now(), updated_at = now() WHERE user_id = :u AND status = 'INVITED'").param("u", u.id()).update();
    } else if (type == UserType.ADMIN) {
      jdbc.sql("UPDATE platform_admins SET status = 'ACTIVE' WHERE user_id = :u AND status = 'INVITED'").param("u", u.id()).update();
    }
    audit.log("auth.invite_accepted", "USER", u.id(), null, type.name());
    return login(type, new LoginRequest(u.email(), r.password(), null, null), client);
  }

  /** Creates an invitation token for an already created user and mails the link. */
  @Transactional
  public void sendInvite(UUID userId, UserType type, String to, String contextName, String payload) {
    String token = Crypto.randomToken(32);
    jdbc.sql("INSERT INTO user_tokens (id, user_id, kind, token_hash, payload, expires_at) VALUES (:id, :u, 'INVITE', :h, :p, :exp)")
        .param("id", Ids.next()).param("u", userId).param("h", Crypto.sha256(token)).param("p", payload)
        .param("exp", java.sql.Timestamp.from(Instant.now().plus(Duration.ofDays(7)))).update();
    email.queue(to, "AzTrip: dəvət", "Salam,\n\n" + contextName + " sizi AzTrip platformasına dəvət edib. Hesabı aktivləşdirmək üçün keçidə daxil olun:\n"
        + baseUrl(type) + "/auth/accept-invite?token=" + token + "\n\nKeçid 7 gün etibarlıdır.");
  }

  // ----- MFA -----
  @Transactional
  public MfaSetupResponse mfaSetup(UUID userId) {
    UserRow u = requireUser(userId);
    if (u.mfaEnabled()) throw ApiException.conflict("MFA_ALREADY_ENABLED", "İki mərhələli doğrulama artıq aktivdir");
    String secret = mfa.newSecret();
    jdbc.sql("UPDATE users SET mfa_secret_enc = :s WHERE id = :id").param("s", crypto.encrypt(secret)).param("id", userId).update();
    return new MfaSetupResponse(secret, mfa.otpAuthUri(u.email(), secret));
  }

  @Transactional
  public void mfaEnable(UUID userId, String code) {
    UserRow u = requireUser(userId);
    if (u.mfaSecretEnc() == null || !mfa.verify(crypto.decrypt(u.mfaSecretEnc()), code))
      throw ApiException.invalid("code", "INVALID_MFA", "Doğrulama kodu yanlışdır");
    jdbc.sql("UPDATE users SET mfa_enabled = true WHERE id = :id").param("id", userId).update();
    audit.log("auth.mfa_enabled", "USER", userId, null, null);
  }

  @Transactional
  public void mfaDisable(UUID userId, String password, String code) {
    UserRow u = requireUser(userId);
    if (!u.mfaEnabled()) return;
    if (u.passwordHash() == null || !encoder.matches(password, u.passwordHash()) || !mfa.verify(crypto.decrypt(u.mfaSecretEnc()), code))
      throw ApiException.invalid("code", "INVALID_MFA", "Parol və ya kod yanlışdır");
    jdbc.sql("UPDATE users SET mfa_enabled = false, mfa_secret_enc = NULL WHERE id = :id").param("id", userId).update();
    audit.log("auth.mfa_disabled", "USER", userId, null, null);
  }
}
