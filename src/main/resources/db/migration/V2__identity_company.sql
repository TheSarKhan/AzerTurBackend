-- ===== Users and sessions =====
CREATE TABLE users (
  id                    uuid PRIMARY KEY,
  email                 varchar(254) NOT NULL,
  phone                 varchar(32),
  password_hash         varchar(100),
  full_name             varchar(160) NOT NULL,
  user_type             varchar(16) NOT NULL CHECK (user_type IN ('CUSTOMER','BUSINESS','ADMIN')),
  status                varchar(24) NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE','PENDING_VERIFICATION','DISABLED')),
  locale                varchar(5) NOT NULL DEFAULT 'az',
  email_verified_at     timestamptz,
  failed_login_attempts int NOT NULL DEFAULT 0,
  locked_until          timestamptz,
  last_login_at         timestamptz,
  password_changed_at   timestamptz,
  mfa_secret_enc        varchar(300),
  mfa_enabled           boolean NOT NULL DEFAULT false,
  created_at            timestamptz NOT NULL DEFAULT now(),
  updated_at            timestamptz NOT NULL DEFAULT now(),
  version               bigint NOT NULL DEFAULT 0
);
CREATE UNIQUE INDEX ux_users_email_type ON users (lower(email), user_type);
CREATE INDEX ix_users_phone ON users (phone) WHERE phone IS NOT NULL;

CREATE TABLE refresh_tokens (
  id          uuid PRIMARY KEY,
  user_id     uuid NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  family_id   uuid NOT NULL,
  token_hash  varchar(64) NOT NULL UNIQUE,
  company_id  uuid,
  member_id   uuid,
  expires_at  timestamptz NOT NULL,
  used_at     timestamptz,
  revoked_at  timestamptz,
  ip          varchar(64),
  user_agent  varchar(300),
  created_at  timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_refresh_user ON refresh_tokens (user_id);
CREATE INDEX ix_refresh_family ON refresh_tokens (family_id);

CREATE TABLE user_tokens (
  id          uuid PRIMARY KEY,
  user_id     uuid NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  kind        varchar(24) NOT NULL CHECK (kind IN ('EMAIL_VERIFY','PASSWORD_RESET','INVITE')),
  token_hash  varchar(64) NOT NULL UNIQUE,
  payload     varchar(200),
  expires_at  timestamptz NOT NULL,
  used_at     timestamptz,
  created_at  timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_user_tokens_user ON user_tokens (user_id, kind);

-- ===== Permissions and roles (company scoped and platform scoped) =====
CREATE TABLE permissions (
  code        varchar(80) PRIMARY KEY,
  scope       varchar(10) NOT NULL CHECK (scope IN ('COMPANY','PLATFORM')),
  module      varchar(40) NOT NULL,
  description varchar(200) NOT NULL
);

CREATE TABLE companies (
  id                    uuid PRIMARY KEY,
  legal_name            varchar(200) NOT NULL,
  brand_name            varchar(120) NOT NULL,
  slug                  varchar(140) NOT NULL UNIQUE,
  voen                  varchar(10),
  activity_type         varchar(30) NOT NULL DEFAULT 'TRAVEL_AGENCY'
                        CHECK (activity_type IN ('TOUR_OPERATOR','TRAVEL_AGENCY','HOTEL','TRANSPORT','GUIDE','OTHER')),
  description           text,
  address               varchar(300),
  city_id               uuid REFERENCES cities(id),
  email                 varchar(254),
  phone                 varchar(32),
  website               varchar(200),
  instagram             varchar(200),
  facebook              varchar(200),
  whatsapp              varchar(32),
  representative_name   varchar(160),
  representative_phone  varchar(32),
  representative_position varchar(100),
  logo_file_id          uuid,
  cover_file_id         uuid,
  status                varchar(20) NOT NULL DEFAULT 'DRAFT'
                        CHECK (status IN ('DRAFT','PENDING_REVIEW','UNDER_REVIEW','REVISION_REQUIRED','APPROVED','REJECTED','SUSPENDED','DEACTIVATED')),
  status_reason         text,
  submitted_at          timestamptz,
  reviewed_at           timestamptz,
  reviewed_by           uuid,
  approved_at           timestamptz,
  hold_hours            int NOT NULL DEFAULT 24 CHECK (hold_hours BETWEEN 1 AND 720),
  created_by            uuid,
  created_at            timestamptz NOT NULL DEFAULT now(),
  updated_at            timestamptz NOT NULL DEFAULT now(),
  version               bigint NOT NULL DEFAULT 0
);
CREATE UNIQUE INDEX ux_companies_voen ON companies (voen) WHERE voen IS NOT NULL AND status NOT IN ('REJECTED','DEACTIVATED');
CREATE INDEX ix_companies_status ON companies (status, created_at DESC);
CREATE INDEX ix_companies_name_trgm ON companies USING gin (lower(brand_name) gin_trgm_ops);

CREATE TABLE roles (
  id          uuid PRIMARY KEY,
  scope       varchar(10) NOT NULL CHECK (scope IN ('COMPANY','PLATFORM')),
  company_id  uuid REFERENCES companies(id) ON DELETE CASCADE,
  code        varchar(40) NOT NULL,
  name        varchar(80) NOT NULL,
  description varchar(250),
  is_system   boolean NOT NULL DEFAULT false,
  is_template boolean NOT NULL DEFAULT false,
  created_at  timestamptz NOT NULL DEFAULT now(),
  updated_at  timestamptz NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX ux_roles_company_code ON roles (company_id, code) WHERE company_id IS NOT NULL;
CREATE UNIQUE INDEX ux_roles_template_code ON roles (scope, code) WHERE company_id IS NULL;

CREATE TABLE role_permissions (
  role_id         uuid NOT NULL REFERENCES roles(id) ON DELETE CASCADE,
  permission_code varchar(80) NOT NULL REFERENCES permissions(code),
  PRIMARY KEY (role_id, permission_code)
);

CREATE TABLE company_members (
  id         uuid PRIMARY KEY,
  company_id uuid NOT NULL REFERENCES companies(id) ON DELETE CASCADE,
  user_id    uuid NOT NULL REFERENCES users(id),
  role_id    uuid NOT NULL REFERENCES roles(id),
  status     varchar(12) NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('INVITED','ACTIVE','DISABLED')),
  job_title  varchar(100),
  invited_by uuid,
  joined_at  timestamptz,
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (company_id, user_id)
);
CREATE INDEX ix_members_user ON company_members (user_id);
CREATE INDEX ix_members_role ON company_members (role_id);

CREATE TABLE platform_admins (
  user_id    uuid PRIMARY KEY REFERENCES users(id),
  role_id    uuid NOT NULL REFERENCES roles(id),
  status     varchar(12) NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('INVITED','ACTIVE','DISABLED')),
  created_by uuid,
  created_at timestamptz NOT NULL DEFAULT now()
);

-- ===== Files =====
CREATE TABLE file_assets (
  id               uuid PRIMARY KEY,
  owner_company_id uuid REFERENCES companies(id) ON DELETE SET NULL,
  uploader_user_id uuid,
  purpose          varchar(20) NOT NULL CHECK (purpose IN ('LOGO','COVER','DOCUMENT','TOUR_MEDIA','BANNER','AVATAR','OTHER')),
  visibility       varchar(8) NOT NULL CHECK (visibility IN ('PUBLIC','PRIVATE')),
  storage_key      varchar(300) NOT NULL UNIQUE,
  original_name    varchar(255) NOT NULL,
  content_type     varchar(100) NOT NULL,
  size_bytes       bigint NOT NULL,
  sha256           varchar(64) NOT NULL,
  created_at       timestamptz NOT NULL DEFAULT now(),
  deleted_at       timestamptz
);
CREATE INDEX ix_files_company ON file_assets (owner_company_id, created_at DESC);

ALTER TABLE companies ADD CONSTRAINT fk_company_logo FOREIGN KEY (logo_file_id) REFERENCES file_assets(id) ON DELETE SET NULL;
ALTER TABLE companies ADD CONSTRAINT fk_company_cover FOREIGN KEY (cover_file_id) REFERENCES file_assets(id) ON DELETE SET NULL;

-- ===== Company data =====
CREATE TABLE company_service_categories (
  company_id  uuid NOT NULL REFERENCES companies(id) ON DELETE CASCADE,
  category_id uuid NOT NULL REFERENCES service_categories(id),
  PRIMARY KEY (company_id, category_id)
);
CREATE INDEX ix_company_categories_cat ON company_service_categories (category_id);

CREATE TABLE company_documents (
  id          uuid PRIMARY KEY,
  company_id  uuid NOT NULL REFERENCES companies(id) ON DELETE CASCADE,
  kind        varchar(24) NOT NULL CHECK (kind IN ('VOEN_CERTIFICATE','LICENSE','CHARTER','ID_COPY','BANK_LETTER','OTHER')),
  file_id     uuid NOT NULL REFERENCES file_assets(id),
  status      varchar(10) NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING','ACCEPTED','REJECTED')),
  review_note varchar(500),
  uploaded_by uuid,
  created_at  timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_company_documents_company ON company_documents (company_id);

CREATE TABLE company_bank_accounts (
  id             uuid PRIMARY KEY,
  company_id     uuid NOT NULL REFERENCES companies(id) ON DELETE CASCADE,
  bank_name      varchar(120) NOT NULL,
  account_holder varchar(200) NOT NULL,
  iban           varchar(34) NOT NULL,
  swift          varchar(11),
  currency       varchar(3) NOT NULL REFERENCES currencies(code),
  is_primary     boolean NOT NULL DEFAULT false,
  created_at     timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_bank_accounts_company ON company_bank_accounts (company_id);

CREATE TABLE company_status_history (
  id            uuid PRIMARY KEY,
  company_id    uuid NOT NULL REFERENCES companies(id) ON DELETE CASCADE,
  from_status   varchar(20),
  to_status     varchar(20) NOT NULL,
  reason        text,
  actor_user_id uuid,
  created_at    timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_company_history ON company_status_history (company_id, created_at DESC);

-- ===== Cross cutting: audit, notifications, e-mail, idempotency =====
CREATE TABLE audit_logs (
  id            uuid PRIMARY KEY,
  actor_user_id uuid,
  actor_type    varchar(16),
  company_id    uuid,
  action        varchar(80) NOT NULL,
  entity_type   varchar(50),
  entity_id     varchar(64),
  ip            varchar(64),
  user_agent    varchar(300),
  detail        text,
  created_at    timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_audit_company ON audit_logs (company_id, created_at DESC) WHERE company_id IS NOT NULL;
CREATE INDEX ix_audit_entity ON audit_logs (entity_type, entity_id, created_at DESC);
CREATE INDEX ix_audit_actor ON audit_logs (actor_user_id, created_at DESC);
CREATE INDEX ix_audit_created ON audit_logs (created_at DESC);

CREATE TABLE notifications (
  id         uuid PRIMARY KEY,
  user_id    uuid NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  company_id uuid,
  type       varchar(50) NOT NULL,
  title      varchar(200) NOT NULL,
  body       varchar(1000),
  link       varchar(300),
  read_at    timestamptz,
  created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_notifications_user ON notifications (user_id, created_at DESC);
CREATE INDEX ix_notifications_unread ON notifications (user_id) WHERE read_at IS NULL;

CREATE TABLE email_outbox (
  id              uuid PRIMARY KEY,
  to_email        varchar(254) NOT NULL,
  subject         varchar(250) NOT NULL,
  body            text NOT NULL,
  status          varchar(10) NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING','SENT','FAILED')),
  attempts        int NOT NULL DEFAULT 0,
  last_error      varchar(500),
  next_attempt_at timestamptz NOT NULL DEFAULT now(),
  created_at      timestamptz NOT NULL DEFAULT now(),
  sent_at         timestamptz
);
CREATE INDEX ix_email_outbox_due ON email_outbox (next_attempt_at) WHERE status = 'PENDING';

CREATE TABLE idempotency_keys (
  id         uuid PRIMARY KEY,
  scope      varchar(40) NOT NULL,
  key_hash   varchar(64) NOT NULL,
  result_id  uuid,
  created_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (scope, key_hash)
);

-- ===== Permission catalogue =====
INSERT INTO permissions (code, scope, module, description) VALUES
  ('dashboard.view','COMPANY','dashboard','Dashboard-a baxış'),
  ('services.view','COMPANY','services','Xidmətlərə baxış'),
  ('services.create','COMPANY','services','Xidmət yaratmaq'),
  ('services.update','COMPANY','services','Xidməti redaktə etmək'),
  ('services.delete','COMPANY','services','Xidməti arxivləmək/silmək'),
  ('services.submit','COMPANY','services','Xidməti moderasiyaya göndərmək və yayımı idarə etmək'),
  ('bookings.view','COMPANY','bookings','Rezervasiyalara baxış'),
  ('bookings.create','COMPANY','bookings','Manual rezervasiya yaratmaq'),
  ('bookings.update','COMPANY','bookings','Rezervasiyanı redaktə etmək'),
  ('bookings.confirm','COMPANY','bookings','Rezervasiyanı təsdiq/imtina etmək'),
  ('bookings.export','COMPANY','bookings','Rezervasiyaları ixrac etmək'),
  ('payments.record','COMPANY','bookings','Ödəniş və qaytarma qeydi'),
  ('customers.view','COMPANY','customers','Müştərilərə baxış'),
  ('customers.create','COMPANY','customers','Müştəri yaratmaq'),
  ('customers.update','COMPANY','customers','Müştərini redaktə etmək'),
  ('customers.delete','COMPANY','customers','Müştərini silmək'),
  ('customers.export','COMPANY','customers','Müştəriləri ixrac etmək'),
  ('leads.view','COMPANY','leads','Müraciətlərə baxış'),
  ('leads.create','COMPANY','leads','Müraciət yaratmaq'),
  ('leads.update','COMPANY','leads','Müraciəti redaktə etmək'),
  ('leads.delete','COMPANY','leads','Müraciəti silmək'),
  ('tasks.manage','COMPANY','leads','Tapşırıqları idarə etmək'),
  ('quotations.view','COMPANY','quotations','Təkliflərə baxış'),
  ('quotations.create','COMPANY','quotations','Təklif yaratmaq'),
  ('quotations.update','COMPANY','quotations','Təklifi redaktə etmək'),
  ('quotations.send','COMPANY','quotations','Təklifi göndərmək'),
  ('quotations.delete','COMPANY','quotations','Təklifi silmək'),
  ('requests.view','COMPANY','requests','Səyahət sorğularına baxış'),
  ('requests.offer','COMPANY','requests','Sorğuya təklif vermək'),
  ('finance.view','COMPANY','finance','Maliyyəyə baxış'),
  ('finance.manage','COMPANY','finance','Xərc və maliyyə qeydləri'),
  ('finance.export','COMPANY','finance','Maliyyə ixracı'),
  ('reports.view','COMPANY','reports','Hesabatlara baxış'),
  ('reports.export','COMPANY','reports','Hesabatları ixrac etmək'),
  ('employees.view','COMPANY','employees','Əməkdaşlara baxış'),
  ('employees.invite','COMPANY','employees','Əməkdaş dəvət etmək'),
  ('employees.update','COMPANY','employees','Əməkdaşı redaktə etmək'),
  ('employees.delete','COMPANY','employees','Əməkdaşı deaktiv etmək'),
  ('roles.view','COMPANY','roles','Rollara baxış'),
  ('roles.manage','COMPANY','roles','Rolları idarə etmək'),
  ('settings.view','COMPANY','settings','Tənzimləmələrə baxış'),
  ('settings.update','COMPANY','settings','Tənzimləmələri dəyişmək'),
  ('notifications.view','COMPANY','notifications','Bildirişlərə baxış'),
  ('platform.dashboard.view','PLATFORM','dashboard','Admin dashboard'),
  ('platform.companies.view','PLATFORM','companies','Şirkətlərə baxış'),
  ('platform.companies.review','PLATFORM','companies','Şirkət qeydiyyatını yoxlamaq'),
  ('platform.companies.suspend','PLATFORM','companies','Şirkəti dayandırmaq'),
  ('platform.customers.view','PLATFORM','customers','Müştərilərə baxış'),
  ('platform.listings.view','PLATFORM','listings','Elanlara baxış'),
  ('platform.listings.moderate','PLATFORM','listings','Elanları moderasiya etmək'),
  ('platform.bookings.view','PLATFORM','bookings','Rezervasiyalara baxış'),
  ('platform.requests.view','PLATFORM','requests','Səyahət sorğularına baxış'),
  ('platform.commission.view','PLATFORM','commission','Komissiyaya baxış'),
  ('platform.commission.manage','PLATFORM','commission','Komissiya qaydalarını idarə etmək'),
  ('platform.settlements.manage','PLATFORM','commission','Hesablaşmaları idarə etmək'),
  ('platform.premium.manage','PLATFORM','premium','Premium və bannerlər'),
  ('platform.support.view','PLATFORM','support','Dəstək müraciətlərinə baxış'),
  ('platform.support.manage','PLATFORM','support','Dəstək müraciətlərini idarə etmək'),
  ('platform.content.manage','PLATFORM','content','Məzmun və FAQ'),
  ('platform.config.manage','PLATFORM','config','Konfiqurasiya'),
  ('platform.admins.view','PLATFORM','admins','Adminlərə baxış'),
  ('platform.admins.manage','PLATFORM','admins','Adminləri idarə etmək'),
  ('platform.roles.manage','PLATFORM','admins','Admin rollarını idarə etmək'),
  ('platform.audit.view','PLATFORM','audit','Audit jurnalı'),
  ('platform.export','PLATFORM','export','Məlumat ixracı'),
  ('platform.private_data.access','PLATFORM','support','Müstəsna dəstək girişi (auditlə)');

-- ===== Role templates =====
INSERT INTO roles (id, scope, company_id, code, name, description, is_system, is_template) VALUES
  (gen_random_uuid(),'COMPANY',NULL,'OWNER','Rəhbər','Bütün icazələr',true,true),
  (gen_random_uuid(),'COMPANY',NULL,'MANAGER','Menecer','Əməliyyat idarəetməsi',false,true),
  (gen_random_uuid(),'COMPANY',NULL,'SALES','Satış meneceri','Müştəri, müraciət və rezervasiya',false,true),
  (gen_random_uuid(),'COMPANY',NULL,'ACCOUNTANT','Mühasib','Maliyyə və hesabatlar',false,true),
  (gen_random_uuid(),'COMPANY',NULL,'OPERATOR','Operator','Rezervasiya və xidmət əməliyyatları',false,true),
  (gen_random_uuid(),'PLATFORM',NULL,'SUPER_ADMIN','Super admin','Bütün icazələr',true,true),
  (gen_random_uuid(),'PLATFORM',NULL,'MODERATOR','Moderator','Şirkət və elan yoxlaması',false,true),
  (gen_random_uuid(),'PLATFORM',NULL,'SUPPORT','Dəstək','Dəstək və müştərilər',false,true),
  (gen_random_uuid(),'PLATFORM',NULL,'FINANCE_ADMIN','Maliyyə admini','Komissiya və hesablaşma',false,true);

INSERT INTO role_permissions (role_id, permission_code)
SELECT r.id, p.code FROM roles r JOIN permissions p ON p.scope = r.scope
WHERE r.company_id IS NULL AND r.code IN ('OWNER','SUPER_ADMIN');

INSERT INTO role_permissions (role_id, permission_code)
SELECT r.id, p.code FROM roles r JOIN permissions p ON p.scope = 'COMPANY'
WHERE r.company_id IS NULL AND r.code = 'MANAGER'
  AND p.code NOT IN ('roles.manage','employees.delete','settings.update','finance.export');

INSERT INTO role_permissions (role_id, permission_code)
SELECT r.id, p.code FROM roles r JOIN permissions p ON p.code IN
  ('dashboard.view','services.view','bookings.view','bookings.create','bookings.update','bookings.confirm','payments.record',
   'customers.view','customers.create','customers.update','leads.view','leads.create','leads.update','tasks.manage',
   'quotations.view','quotations.create','quotations.update','quotations.send','requests.view','requests.offer','notifications.view')
WHERE r.company_id IS NULL AND r.code = 'SALES';

INSERT INTO role_permissions (role_id, permission_code)
SELECT r.id, p.code FROM roles r JOIN permissions p ON p.code IN
  ('dashboard.view','bookings.view','payments.record','customers.view','finance.view','finance.manage','finance.export',
   'reports.view','reports.export','notifications.view')
WHERE r.company_id IS NULL AND r.code = 'ACCOUNTANT';

INSERT INTO role_permissions (role_id, permission_code)
SELECT r.id, p.code FROM roles r JOIN permissions p ON p.code IN
  ('dashboard.view','services.view','services.update','bookings.view','bookings.update','bookings.confirm',
   'customers.view','notifications.view')
WHERE r.company_id IS NULL AND r.code = 'OPERATOR';

INSERT INTO role_permissions (role_id, permission_code)
SELECT r.id, p.code FROM roles r JOIN permissions p ON p.code IN
  ('platform.dashboard.view','platform.companies.view','platform.companies.review','platform.listings.view',
   'platform.listings.moderate','platform.support.view')
WHERE r.company_id IS NULL AND r.code = 'MODERATOR';

INSERT INTO role_permissions (role_id, permission_code)
SELECT r.id, p.code FROM roles r JOIN permissions p ON p.code IN
  ('platform.dashboard.view','platform.customers.view','platform.bookings.view','platform.requests.view',
   'platform.support.view','platform.support.manage','platform.companies.view')
WHERE r.company_id IS NULL AND r.code = 'SUPPORT';

INSERT INTO role_permissions (role_id, permission_code)
SELECT r.id, p.code FROM roles r JOIN permissions p ON p.code IN
  ('platform.dashboard.view','platform.companies.view','platform.bookings.view','platform.commission.view',
   'platform.commission.manage','platform.settlements.manage','platform.export')
WHERE r.company_id IS NULL AND r.code = 'FINANCE_ADMIN';
