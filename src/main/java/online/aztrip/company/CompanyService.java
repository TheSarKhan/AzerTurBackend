package online.aztrip.company;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import online.aztrip.audit.AuditService;
import online.aztrip.common.*;
import online.aztrip.company.CompanyDtos.*;
import online.aztrip.identity.AuthDtos.AuthResponse;
import online.aztrip.identity.AuthService;
import online.aztrip.identity.UserType;
import online.aztrip.notification.EmailService;
import online.aztrip.notification.NotificationService;
import online.aztrip.security.CurrentUser;
import online.aztrip.security.PrincipalLoader;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class CompanyService {
  private final CompanyRepository companies;
  private final JdbcClient jdbc;
  private final AuthService auth;
  private final AuditService audit;
  private final NotificationService notifications;
  private final EmailService email;
  private final PrincipalLoader loader;
  private final AppProperties props;

  /** Allowed status changes. Business transitions (submit) and admin decisions share one table. */
  private static final Map<String, Set<String>> TRANSITIONS =
      Map.of(
          "DRAFT", Set.of("PENDING_REVIEW"),
          "PENDING_REVIEW", Set.of("UNDER_REVIEW", "APPROVED", "REJECTED", "REVISION_REQUIRED"),
          "UNDER_REVIEW", Set.of("APPROVED", "REJECTED", "REVISION_REQUIRED"),
          "REVISION_REQUIRED", Set.of("PENDING_REVIEW", "REJECTED"),
          "APPROVED", Set.of("SUSPENDED", "DEACTIVATED"),
          "SUSPENDED", Set.of("APPROVED", "DEACTIVATED"),
          "REJECTED", Set.of("REVISION_REQUIRED"),
          "DEACTIVATED", Set.of());

  // ---------- registration ----------
  @Transactional
  public AuthResponse register(PartnerRegistrationRequest r, ClientInfo client) {
    Created created = create(r, true);
    return auth.startSession(created.userId(), created.company().getId(), created.memberId(), client);
  }

  /**
   * The short way in: the company only asks to join. The application goes straight to the admins; documents, bank account and
   * profile can be filled in after approval. Nobody is signed in, and the development auto-approve switch does not apply.
   */
  @Transactional
  public void apply(PartnerRegistrationRequest r) {
    if (blank(r.voen())) throw ApiException.invalid("voen", "VOEN_REQUIRED", "VÖEN tələb olunur");
    // Everything that can be refused is checked before we look at the address: otherwise a refusal would tell whether it is taken.
    online.aztrip.identity.AuthService.validateName(r.fullName());
    online.aztrip.identity.AuthService.validatePassword(r.password());
    validActivity(r.activityType());
    requireCategories(r.categoryIds());
    if (jdbc.sql("SELECT EXISTS (SELECT 1 FROM companies WHERE voen = :v AND status NOT IN ('REJECTED','DEACTIVATED'))").param("v", r.voen()).query(Boolean.class).single())
      throw ApiException.conflict("VOEN_TAKEN", "Bu VÖEN ilə şirkət artıq qeydiyyatdadır");
    if (auth.isTaken(r.email(), UserType.BUSINESS)) {
      auth.notifyExisting(UserType.BUSINESS, r.email(), r.password());
      return;
    }
    Created created = create(r, true);
    Company c = created.company();
    c.setSubmittedAt(java.time.Instant.now());
    transition(c, "PENDING_REVIEW", null, created.userId());
    announce(c);
  }

  private void announce(Company c) {
    String link = "/companies/" + c.getId();
    notifications.toAdminsWithEmail("platform.companies.review", "company.submitted", "Yeni şirkət yoxlama gözləyir", c.getBrandName(), link, props.getUrls().getAdmin() + link);
  }

  /** An administrator opens the account for a company: it is approved at once and the owner signs in with the given password. */
  @Transactional
  public CompanyView createByAdmin(PartnerRegistrationRequest r) {
    if (blank(r.voen())) throw ApiException.invalid("voen", "VOEN_REQUIRED", "VÖEN tələb olunur");
    Created created = create(r, false);
    Company c = created.company();
    c.setSubmittedAt(java.time.Instant.now());
    transition(c, "PENDING_REVIEW", null, created.userId());
    verifyOwnerEmail(c.getId());
    transition(c, "APPROVED", null, CurrentUser.userId());
    email.queue(c.getEmail(), "AzTrip: şirkət hesabınız hazırdır",
        "Salam " + c.getRepresentativeName() + ",\n\n" + c.getBrandName() + " üçün AzTrip-də hesab açıldı.\nGiriş: " + props.getUrls().getBusiness()
            + "\nE-poçt: " + c.getEmail() + "\n\nParolu administratordan alın və ya \"Şifrəni unutdum\" ilə özünüz təyin edin.");
    audit.log("company.created_by_admin", "COMPANY", c.getId(), c.getId(), c.getBrandName());
    return toView(c);
  }

  private record Created(UUID userId, Company company, UUID memberId) {}

  private Created create(PartnerRegistrationRequest r, boolean sendVerification) {
    UUID userId = auth.createUser(r.email(), r.fullName(), r.phone(), r.password(), UserType.BUSINESS, "ACTIVE");
    Company c = new Company();
    c.setLegalName(r.legalName().trim());
    c.setBrandName(r.brandName().trim());
    c.setSlug(uniqueSlug(r.brandName()));
    c.setVoen(r.voen());
    c.setActivityType(validActivity(r.activityType()));
    c.setEmail(Text.email(r.email()));
    c.setPhone(Text.phone(r.phone()));
    c.setRepresentativeName(r.fullName().trim());
    c.setRepresentativePhone(Text.phone(r.phone()));
    c.setStatus("DRAFT");
    c.setHoldHours(defaultHoldHours());
    c.setCreatedBy(userId);
    try {
      companies.saveAndFlush(c);
    } catch (org.springframework.dao.DataIntegrityViolationException e) {
      throw ApiException.conflict("VOEN_TAKEN", "Bu VÖEN ilə şirkət artıq qeydiyyatdadır");
    }
    UUID ownerRole = copyRoleTemplates(c.getId());
    UUID memberId = Ids.next();
    jdbc.sql("INSERT INTO company_members (id, company_id, user_id, role_id, status, joined_at) VALUES (:id, :c, :u, :r, 'ACTIVE', now())")
        .param("id", memberId).param("c", c.getId()).param("u", userId).param("r", ownerRole).update();
    syncCategories(c.getId(), r.categoryIds());
    jdbc.sql("INSERT INTO company_status_history (id, company_id, from_status, to_status, actor_user_id) VALUES (:id, :c, NULL, 'DRAFT', :u)")
        .param("id", Ids.next()).param("c", c.getId()).param("u", userId).update();
    if (sendVerification) auth.sendVerification(userId, UserType.BUSINESS, Text.email(r.email()));
    audit.log("company.registered", "COMPANY", c.getId(), c.getId(), c.getBrandName());
    return new Created(userId, c, memberId);
  }

  private int defaultHoldHours() {
    String v = jdbc.sql("SELECT value FROM system_config WHERE key = 'booking.default_hold_hours'").query(String.class).optional().orElse("24");
    try {
      return Integer.parseInt(v);
    } catch (NumberFormatException e) {
      return 24;
    }
  }

  private String validActivity(String type) {
    if (type == null || type.isBlank()) return "TRAVEL_AGENCY";
    if (!Set.of("TOUR_OPERATOR", "TRAVEL_AGENCY", "HOTEL", "TRANSPORT", "GUIDE", "OTHER").contains(type))
      throw ApiException.invalid("activityType", "INVALID_ACTIVITY", "Fəaliyyət növü yanlışdır");
    return type;
  }

  private String uniqueSlug(String brand) {
    String base = Text.slugify(brand);
    String slug = base;
    int i = 2;
    while (companies.existsBySlug(slug)) slug = base + "-" + i++;
    return slug;
  }

  /** Copies the role templates (owner, manager, ...) so each company can later tailor its own roles. */
  public UUID copyRoleTemplates(UUID companyId) {
    jdbc.sql(
            """
            INSERT INTO roles (id, scope, company_id, code, name, description, is_system, is_template)
            SELECT gen_random_uuid(), 'COMPANY', :c, code, name, description, is_system, false
            FROM roles WHERE scope = 'COMPANY' AND company_id IS NULL
            """)
        .param("c", companyId).update();
    jdbc.sql(
            """
            INSERT INTO role_permissions (role_id, permission_code)
            SELECT nr.id, rp.permission_code
            FROM roles nr
            JOIN roles tr ON tr.code = nr.code AND tr.scope = 'COMPANY' AND tr.company_id IS NULL
            JOIN role_permissions rp ON rp.role_id = tr.id
            WHERE nr.company_id = :c
            """)
        .param("c", companyId).update();
    return jdbc.sql("SELECT id FROM roles WHERE company_id = :c AND code = 'OWNER'").param("c", companyId).query(UUID.class).single();
  }

  // ---------- profile ----------
  @Transactional(readOnly = true)
  public CompanyView view(UUID companyId) {
    Company c = companies.findById(companyId).orElseThrow(() -> ApiException.notFound("COMPANY_NOT_FOUND", "Şirkət tapılmadı"));
    return toView(c);
  }

  private CompanyView toView(Company c) {
    List<UUID> categories = jdbc.sql("SELECT category_id FROM company_service_categories WHERE company_id = :c").param("c", c.getId()).query(UUID.class).list();
    boolean verified = c.getCreatedBy() != null
        && Boolean.TRUE.equals(jdbc.sql("SELECT email_verified_at IS NOT NULL FROM users WHERE id = :u").param("u", c.getCreatedBy()).query(Boolean.class).optional().orElse(false));
    return new CompanyView(c.getId(), c.getLegalName(), c.getBrandName(), c.getSlug(), c.getVoen(), c.getActivityType(), c.getDescription(),
        c.getAddress(), c.getCityId(), c.getEmail(), c.getPhone(), c.getWebsite(), c.getInstagram(), c.getFacebook(), c.getWhatsapp(),
        c.getRepresentativeName(), c.getRepresentativePhone(), c.getRepresentativePosition(), c.getLogoFileId(), c.getCoverFileId(),
        c.getStatus(), c.getStatusReason(), c.getSubmittedAt(), c.getApprovedAt(), c.getHoldHours(), categories, verified);
  }

  @Transactional
  public CompanyView update(UUID companyId, UpdateCompanyRequest r) {
    Company c = load(companyId);
    if ("DEACTIVATED".equals(c.getStatus())) throw ApiException.conflict("COMPANY_DEACTIVATED", "Şirkət deaktiv edilib");
    boolean locked = Set.of("APPROVED", "SUSPENDED").contains(c.getStatus());
    if (locked && ((r.voen() != null && !r.voen().equals(c.getVoen())) || (r.legalName() != null && !r.legalName().equals(c.getLegalName()))))
      throw ApiException.conflict("LEGAL_DATA_LOCKED", "Hüquqi ad və VÖEN təsdiqdən sonra dəyişdirilə bilməz, dəstəyə müraciət edin");
    if (r.legalName() != null && !locked) c.setLegalName(r.legalName().trim());
    c.setBrandName(r.brandName().trim());
    if (!locked) c.setVoen(Text.blankToNull(r.voen()));
    if (r.activityType() != null) c.setActivityType(validActivity(r.activityType()));
    c.setDescription(Text.blankToNull(r.description()));
    c.setAddress(Text.blankToNull(r.address()));
    c.setCityId(r.cityId());
    c.setEmail(Text.email(Text.blankToNull(r.email())));
    c.setPhone(Text.phone(r.phone()));
    c.setWebsite(Text.blankToNull(r.website()));
    c.setInstagram(Text.blankToNull(r.instagram()));
    c.setFacebook(Text.blankToNull(r.facebook()));
    c.setWhatsapp(Text.phone(r.whatsapp()));
    c.setRepresentativeName(Text.blankToNull(r.representativeName()));
    c.setRepresentativePhone(Text.phone(r.representativePhone()));
    c.setRepresentativePosition(Text.blankToNull(r.representativePosition()));
    if (r.logoFileId() != null) c.setLogoFileId(ownedFile(companyId, r.logoFileId()));
    if (r.coverFileId() != null) c.setCoverFileId(ownedFile(companyId, r.coverFileId()));
    try {
      companies.saveAndFlush(c);
    } catch (org.springframework.dao.DataIntegrityViolationException e) {
      throw ApiException.conflict("VOEN_TAKEN", "Bu VÖEN ilə şirkət artıq qeydiyyatdadır");
    }
    audit.log("company.updated", "COMPANY", companyId, companyId, null);
    return toView(c);
  }

  @Transactional
  public CompanyView updateSettings(UUID companyId, SettingsRequest r) {
    Company c = load(companyId);
    c.setHoldHours(r.holdHours());
    companies.save(c);
    if (r.categoryIds() != null) syncCategories(companyId, r.categoryIds());
    audit.log("company.settings_updated", "COMPANY", companyId, companyId, "holdHours=" + r.holdHours());
    return toView(c);
  }

  private void requireCategories(List<UUID> categoryIds) {
    if (categoryIds == null) return;
    for (UUID id : categoryIds.stream().distinct().toList()) {
      if (!jdbc.sql("SELECT EXISTS (SELECT 1 FROM service_categories WHERE id = :id AND active)").param("id", id).query(Boolean.class).single())
        throw ApiException.invalid("categoryIds", "INVALID_CATEGORY", "Kateqoriya tapılmadı");
    }
  }

  void syncCategories(UUID companyId, List<UUID> categoryIds) {
    jdbc.sql("DELETE FROM company_service_categories WHERE company_id = :c").param("c", companyId).update();
    if (categoryIds == null) return;
    for (UUID id : categoryIds.stream().distinct().toList()) {
      int n = jdbc.sql("INSERT INTO company_service_categories (company_id, category_id) SELECT :c, id FROM service_categories WHERE id = :cat AND active")
          .param("c", companyId).param("cat", id).update();
      if (n == 0) throw ApiException.invalid("categoryIds", "INVALID_CATEGORY", "Kateqoriya tapılmadı");
    }
  }

  private UUID ownedFile(UUID companyId, UUID fileId) {
    boolean ok = jdbc.sql("SELECT 1 FROM file_assets WHERE id = :f AND owner_company_id = :c AND deleted_at IS NULL").param("f", fileId).param("c", companyId)
        .query(Integer.class).optional().isPresent();
    if (!ok) throw ApiException.invalid("fileId", "FILE_NOT_FOUND", "Fayl tapılmadı");
    return fileId;
  }

  Company load(UUID id) {
    return companies.findById(id).orElseThrow(() -> ApiException.notFound("COMPANY_NOT_FOUND", "Şirkət tapılmadı"));
  }

  // ---------- documents ----------
  @Transactional(readOnly = true)
  public List<DocumentView> documents(UUID companyId) {
    return jdbc.sql(
            """
            SELECT d.id, d.kind, d.file_id, f.original_name, d.status, d.review_note, d.created_at
            FROM company_documents d JOIN file_assets f ON f.id = d.file_id
            WHERE d.company_id = :c ORDER BY d.created_at DESC
            """)
        .param("c", companyId)
        .query((rs, n) -> new DocumentView(rs.getObject("id", UUID.class), rs.getString("kind"), rs.getObject("file_id", UUID.class), rs.getString("original_name"),
            rs.getString("status"), rs.getString("review_note"), rs.getTimestamp("created_at").toInstant()))
        .list();
  }

  @Transactional
  public DocumentView addDocument(UUID companyId, DocumentRequest r) {
    Company c = load(companyId);
    if (!Set.of("DRAFT", "REVISION_REQUIRED", "APPROVED").contains(c.getStatus()) && !c.getStatus().equals("PENDING_REVIEW"))
      throw ApiException.conflict("COMPANY_LOCKED", "Bu mərhələdə sənəd əlavə etmək olmur");
    ownedFile(companyId, r.fileId());
    if (!Set.of("VOEN_CERTIFICATE", "LICENSE", "CHARTER", "ID_COPY", "BANK_LETTER", "OTHER").contains(r.kind()))
      throw ApiException.invalid("kind", "INVALID_KIND", "Sənəd növü yanlışdır");
    UUID id = Ids.next();
    jdbc.sql("INSERT INTO company_documents (id, company_id, kind, file_id, uploaded_by) VALUES (:id, :c, :k, :f, :u)")
        .param("id", id).param("c", companyId).param("k", r.kind()).param("f", r.fileId()).param("u", CurrentUser.userId()).update();
    audit.log("company.document_added", "COMPANY", companyId, companyId, r.kind());
    return documents(companyId).stream().filter(d -> d.id().equals(id)).findFirst().orElseThrow();
  }

  @Transactional
  public void deleteDocument(UUID companyId, UUID documentId) {
    int n = jdbc.sql("DELETE FROM company_documents WHERE id = :id AND company_id = :c AND status <> 'ACCEPTED'").param("id", documentId).param("c", companyId).update();
    if (n == 0) throw ApiException.notFound("DOCUMENT_NOT_FOUND", "Sənəd tapılmadı və ya təsdiqlənib");
  }

  // ---------- bank accounts ----------
  @Transactional(readOnly = true)
  public List<BankAccountView> bankAccounts(UUID companyId) {
    return jdbc.sql("SELECT * FROM company_bank_accounts WHERE company_id = :c ORDER BY is_primary DESC, created_at").param("c", companyId)
        .query((rs, n) -> new BankAccountView(rs.getObject("id", UUID.class), rs.getString("bank_name"), rs.getString("account_holder"), rs.getString("iban"),
            rs.getString("swift"), rs.getString("currency"), rs.getBoolean("is_primary")))
        .list();
  }

  @Transactional
  public BankAccountView saveBankAccount(UUID companyId, UUID id, BankAccountRequest r) {
    if (!Iban.valid(r.iban())) throw ApiException.invalid("iban", "INVALID_IBAN", "IBAN düzgün deyil");
    boolean currencyOk = jdbc.sql("SELECT 1 FROM currencies WHERE code = :c AND active").param("c", r.currency()).query(Integer.class).optional().isPresent();
    if (!currencyOk) throw ApiException.invalid("currency", "INVALID_CURRENCY", "Valyuta dəstəklənmir");
    UUID accountId = id == null ? Ids.next() : id;
    if (r.primary()) jdbc.sql("UPDATE company_bank_accounts SET is_primary = false WHERE company_id = :c").param("c", companyId).update();
    if (id == null) {
      boolean first = jdbc.sql("SELECT count(*) FROM company_bank_accounts WHERE company_id = :c").param("c", companyId).query(Long.class).single() == 0;
      jdbc.sql("INSERT INTO company_bank_accounts (id, company_id, bank_name, account_holder, iban, swift, currency, is_primary) VALUES (:id, :c, :b, :h, :i, :s, :cur, :p)")
          .param("id", accountId).param("c", companyId).param("b", r.bankName().trim()).param("h", r.accountHolder().trim()).param("i", Iban.normalize(r.iban()))
          .param("s", Text.blankToNull(r.swift())).param("cur", r.currency()).param("p", r.primary() || first).update();
    } else {
      int n = jdbc.sql("UPDATE company_bank_accounts SET bank_name=:b, account_holder=:h, iban=:i, swift=:s, currency=:cur, is_primary=:p WHERE id=:id AND company_id=:c")
          .param("id", id).param("c", companyId).param("b", r.bankName().trim()).param("h", r.accountHolder().trim()).param("i", Iban.normalize(r.iban()))
          .param("s", Text.blankToNull(r.swift())).param("cur", r.currency()).param("p", r.primary()).update();
      if (n == 0) throw ApiException.notFound("BANK_ACCOUNT_NOT_FOUND", "Bank hesabı tapılmadı");
    }
    audit.log("company.bank_account_saved", "COMPANY", companyId, companyId, null);
    return bankAccounts(companyId).stream().filter(b -> b.id().equals(accountId)).findFirst().orElseThrow();
  }

  @Transactional
  public void deleteBankAccount(UUID companyId, UUID id) {
    int n = jdbc.sql("DELETE FROM company_bank_accounts WHERE id = :id AND company_id = :c").param("id", id).param("c", companyId).update();
    if (n == 0) throw ApiException.notFound("BANK_ACCOUNT_NOT_FOUND", "Bank hesabı tapılmadı");
    audit.log("company.bank_account_deleted", "COMPANY", companyId, companyId, null);
  }

  // ---------- review workflow ----------
  @Transactional
  public CompanyView submit(UUID companyId) {
    Company c = load(companyId);
    if (!Set.of("DRAFT", "REVISION_REQUIRED").contains(c.getStatus()))
      throw ApiException.conflict("INVALID_STATUS", "Şirkət bu statusda yoxlamaya göndərilə bilməz");
    Map<String, String> missing = new LinkedHashMap<>();
    if (blank(c.getLegalName())) missing.put("legalName", "Rəsmi ad tələb olunur");
    if (blank(c.getVoen())) missing.put("voen", "VÖEN tələb olunur");
    if (blank(c.getAddress())) missing.put("address", "Ünvan tələb olunur");
    if (blank(c.getPhone())) missing.put("phone", "Telefon tələb olunur");
    if (blank(c.getEmail())) missing.put("email", "E-poçt tələb olunur");
    if (blank(c.getRepresentativeName())) missing.put("representativeName", "Nümayəndə tələb olunur");
    if (blank(c.getDescription())) missing.put("description", "Təsvir tələb olunur");
    if (count("SELECT count(*) FROM company_documents WHERE company_id = :c", companyId) == 0) missing.put("documents", "Ən azı bir sənəd yükləyin");
    if (count("SELECT count(*) FROM company_bank_accounts WHERE company_id = :c", companyId) == 0) missing.put("bankAccounts", "Bank hesabı əlavə edin");
    if (count("SELECT count(*) FROM company_service_categories WHERE company_id = :c", companyId) == 0) missing.put("categoryIds", "Ən azı bir xidmət kateqoriyası seçin");
    boolean verified = Boolean.TRUE.equals(jdbc.sql("SELECT email_verified_at IS NOT NULL FROM users WHERE id = :u").param("u", CurrentUser.userId()).query(Boolean.class).single());
    if (!verified) missing.put("email", "E-poçt ünvanı təsdiqlənməlidir");
    if (!missing.isEmpty()) throw new ApiException(org.springframework.http.HttpStatus.UNPROCESSABLE_ENTITY, "COMPANY_INCOMPLETE", "Qeydiyyat məlumatları tam deyil", missing);
    c.setSubmittedAt(java.time.Instant.now());
    transition(c, "PENDING_REVIEW", null, CurrentUser.userId());
    announce(c);
    if (props.getDev().isAutoApprove()) {
      transition(c, "APPROVED", "Avtomatik təsdiq (inkişaf konfiqurasiyası)", null);
    }
    return toView(c);
  }

  private static boolean blank(String s) {
    return s == null || s.isBlank();
  }

  private long count(String sql, UUID companyId) {
    return jdbc.sql(sql).param("c", companyId).query(Long.class).single();
  }

  /** For environments without e-mail delivery: an admin confirms by hand that the owner's address is real. Audited. */
  @Transactional
  public CompanyView verifyOwnerEmail(UUID companyId) {
    Company c = load(companyId);
    if (c.getCreatedBy() == null) throw ApiException.conflict("NO_OWNER", "Şirkətin sahibi tapılmadı");
    jdbc.sql("UPDATE users SET email_verified_at = COALESCE(email_verified_at, now()), status = CASE WHEN status = 'PENDING_VERIFICATION' THEN 'ACTIVE' ELSE status END, updated_at = now() WHERE id = :u")
        .param("u", c.getCreatedBy()).update();
    audit.log("company.email_verified_manually", "COMPANY", companyId, companyId, null);
    return toView(c);
  }

  /** Admin decisions. Negative decisions need a reason that the company can read. */
  @Transactional
  public CompanyView review(UUID companyId, String action, String reason) {
    Company c = load(companyId);
    String target =
        switch (action) {
          case "START_REVIEW" -> "UNDER_REVIEW";
          case "APPROVE", "REACTIVATE" -> "APPROVED";
          case "REJECT" -> "REJECTED";
          case "REQUEST_REVISION" -> "REVISION_REQUIRED";
          case "SUSPEND" -> "SUSPENDED";
          case "DEACTIVATE" -> "DEACTIVATED";
          default -> throw ApiException.invalid("action", "INVALID_ACTION", "Əməliyyat yanlışdır");
        };
    if (Set.of("REJECT", "REQUEST_REVISION", "SUSPEND", "DEACTIVATE").contains(action) && blank(reason))
      throw ApiException.invalid("reason", "REASON_REQUIRED", "Səbəb qeyd olunmalıdır");
    if (action.equals("APPROVE")) {
      long pendingDocs = count("SELECT count(*) FROM company_documents WHERE company_id = :c AND status = 'REJECTED'", companyId);
      if (pendingDocs > 0) throw ApiException.conflict("DOCUMENT_REJECTED", "Rədd edilmiş sənəd var, əvvəlcə düzəliş istəyin");
    }
    transition(c, target, reason, CurrentUser.userId());
    UUID owner = c.getCreatedBy();
    String title = switch (target) {
      case "APPROVED" -> "Şirkətiniz təsdiqləndi";
      case "REJECTED" -> "Qeydiyyat rədd edildi";
      case "REVISION_REQUIRED" -> "Qeydiyyat üçün düzəliş tələb olunur";
      case "SUSPENDED" -> "Şirkət hesabı dayandırıldı";
      default -> "Şirkət statusu dəyişdi";
    };
    notifications.toCompanyWithEmail(companyId, "settings.view", "company." + target.toLowerCase(), title, blank(reason) ? title : reason, props.getUrls().getBusiness());
    audit.log("company." + action.toLowerCase(), "COMPANY", companyId, companyId, reason);
    return toView(c);
  }

  private void transition(Company c, String target, String reason, UUID actor) {
    String from = c.getStatus();
    if (!TRANSITIONS.getOrDefault(from, Set.of()).contains(target))
      throw ApiException.conflict("INVALID_TRANSITION", "Status " + from + " → " + target + " keçidi mümkün deyil");
    c.setStatus(target);
    c.setStatusReason(reason);
    if (actor != null && !Set.of("PENDING_REVIEW").contains(target)) {
      c.setReviewedAt(java.time.Instant.now());
      c.setReviewedBy(actor);
    }
    if ("APPROVED".equals(target) && c.getApprovedAt() == null) c.setApprovedAt(java.time.Instant.now());
    companies.saveAndFlush(c);
    jdbc.sql("INSERT INTO company_status_history (id, company_id, from_status, to_status, reason, actor_user_id) VALUES (:id, :c, :f, :t, :r, :a)")
        .param("id", Ids.next()).param("c", c.getId()).param("f", from).param("t", target).param("r", reason).param("a", actor).update();
    loader.evictAll();
  }

  @Transactional(readOnly = true)
  public List<HistoryItem> history(UUID companyId) {
    return jdbc.sql(
            """
            SELECT h.from_status, h.to_status, h.reason, h.actor_user_id, u.full_name, h.created_at
            FROM company_status_history h LEFT JOIN users u ON u.id = h.actor_user_id
            WHERE h.company_id = :c ORDER BY h.created_at DESC
            """)
        .param("c", companyId)
        .query((rs, n) -> new HistoryItem(rs.getString("from_status"), rs.getString("to_status"), rs.getString("reason"), rs.getObject("actor_user_id", UUID.class),
            rs.getString("full_name"), rs.getTimestamp("created_at").toInstant()))
        .list();
  }

  @Transactional
  public DocumentView reviewDocument(UUID companyId, UUID documentId, String status, String note) {
    if (!Set.of("ACCEPTED", "REJECTED", "PENDING").contains(status)) throw ApiException.invalid("status", "INVALID_STATUS", "Status yanlışdır");
    if ("REJECTED".equals(status) && blank(note)) throw ApiException.invalid("note", "REASON_REQUIRED", "Rədd səbəbi qeyd olunmalıdır");
    int n = jdbc.sql("UPDATE company_documents SET status = :s, review_note = :n WHERE id = :id AND company_id = :c")
        .param("s", status).param("n", note).param("id", documentId).param("c", companyId).update();
    if (n == 0) throw ApiException.notFound("DOCUMENT_NOT_FOUND", "Sənəd tapılmadı");
    audit.log("company.document_reviewed", "COMPANY", companyId, companyId, status);
    return documents(companyId).stream().filter(d -> d.id().equals(documentId)).findFirst().orElseThrow();
  }
}
