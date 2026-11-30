CREATE SEQUENCE ticket_code_seq START 10001;

CREATE TABLE support_tickets (
  id             uuid PRIMARY KEY,
  code           varchar(20) NOT NULL UNIQUE,
  requester_type varchar(10) NOT NULL CHECK (requester_type IN ('CUSTOMER','COMPANY','GUEST')),
  user_id        uuid REFERENCES users(id),
  company_id     uuid REFERENCES companies(id),
  booking_id     uuid REFERENCES bookings(id),
  name           varchar(160) NOT NULL,
  email          varchar(254),
  phone          varchar(32),
  subject        varchar(200) NOT NULL,
  category       varchar(20) NOT NULL DEFAULT 'GENERAL' CHECK (category IN ('GENERAL','BOOKING','COMPLAINT','TECHNICAL','BILLING','OTHER')),
  status         varchar(20) NOT NULL DEFAULT 'NEW' CHECK (status IN ('NEW','IN_REVIEW','WAITING_COMPANY','WAITING_CUSTOMER','RESOLVED','CLOSED')),
  assigned_admin uuid REFERENCES users(id),
  access_hash    varchar(64),
  created_at     timestamptz NOT NULL DEFAULT now(),
  updated_at     timestamptz NOT NULL DEFAULT now(),
  closed_at      timestamptz
);
CREATE INDEX ix_tickets_status ON support_tickets (status, created_at DESC);
CREATE INDEX ix_tickets_user ON support_tickets (user_id, created_at DESC) WHERE user_id IS NOT NULL;
CREATE INDEX ix_tickets_company ON support_tickets (company_id, created_at DESC) WHERE company_id IS NOT NULL;

CREATE TABLE support_messages (
  id          uuid PRIMARY KEY,
  ticket_id   uuid NOT NULL REFERENCES support_tickets(id) ON DELETE CASCADE,
  author_type varchar(10) NOT NULL CHECK (author_type IN ('REQUESTER','ADMIN','COMPANY','SYSTEM')),
  author_id   uuid,
  author_name varchar(160),
  body        text NOT NULL,
  internal    boolean NOT NULL DEFAULT false,
  created_at  timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_ticket_messages ON support_messages (ticket_id, created_at);

CREATE TABLE content_pages (
  id         uuid PRIMARY KEY,
  kind       varchar(10) NOT NULL CHECK (kind IN ('LEGAL','INFO','FAQ')),
  slug       varchar(80) NOT NULL,
  locale     varchar(5) NOT NULL DEFAULT 'az',
  title      varchar(200) NOT NULL,
  body       text NOT NULL DEFAULT '',
  position   int NOT NULL DEFAULT 0,
  published  boolean NOT NULL DEFAULT false,
  updated_by uuid,
  updated_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (kind, slug, locale)
);
CREATE INDEX ix_content_published ON content_pages (kind, locale, position) WHERE published;

CREATE TABLE faq_items (
  id         uuid PRIMARY KEY,
  locale     varchar(5) NOT NULL DEFAULT 'az',
  audience   varchar(10) NOT NULL DEFAULT 'GENERAL' CHECK (audience IN ('GENERAL','CUSTOMER','COMPANY')),
  question   varchar(300) NOT NULL,
  answer     text NOT NULL,
  position   int NOT NULL DEFAULT 0,
  published  boolean NOT NULL DEFAULT true,
  updated_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_faq ON faq_items (locale, audience, position) WHERE published;

INSERT INTO content_pages (id, kind, slug, title, body, published) VALUES
  (gen_random_uuid(), 'LEGAL', 'terms', 'İstifadə şərtləri', 'Hüquqi mətn təsdiq olunana qədər boş saxlanılır.', false),
  (gen_random_uuid(), 'LEGAL', 'privacy', 'Məxfilik siyasəti', 'Hüquqi mətn təsdiq olunana qədər boş saxlanılır.', false),
  (gen_random_uuid(), 'LEGAL', 'cancellation', 'Ləğv və qaytarma qaydaları', 'Hüquqi mətn təsdiq olunana qədər boş saxlanılır.', false),
  (gen_random_uuid(), 'INFO', 'about', 'Haqqımızda', 'Məzmun əlavə olunacaq.', false);
