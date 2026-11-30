-- ===== CRM =====
CREATE TABLE customers (
  id                 uuid PRIMARY KEY,
  company_id         uuid NOT NULL REFERENCES companies(id),
  full_name          varchar(160) NOT NULL,
  phone              varchar(32),
  email              varchar(254),
  birth_date         date,
  source             varchar(20) NOT NULL DEFAULT 'OFFICE'
                     CHECK (source IN ('MARKETPLACE','PHONE','INSTAGRAM','WHATSAPP','OFFICE','TRAVEL_REQUEST','QUOTATION','OTHER')),
  user_id            uuid REFERENCES users(id),
  assigned_member_id uuid REFERENCES company_members(id),
  notes              text,
  search_text        text NOT NULL DEFAULT '',
  created_at         timestamptz NOT NULL DEFAULT now(),
  updated_at         timestamptz NOT NULL DEFAULT now(),
  deleted_at         timestamptz
);
CREATE INDEX ix_customers_company ON customers (company_id, created_at DESC) WHERE deleted_at IS NULL;
CREATE INDEX ix_customers_phone ON customers (company_id, phone) WHERE phone IS NOT NULL AND deleted_at IS NULL;
CREATE INDEX ix_customers_email ON customers (company_id, lower(email)) WHERE email IS NOT NULL AND deleted_at IS NULL;
CREATE INDEX ix_customers_text ON customers USING gin (search_text gin_trgm_ops);
CREATE INDEX ix_customers_user ON customers (user_id) WHERE user_id IS NOT NULL;

CREATE TABLE leads (
  id                 uuid PRIMARY KEY,
  company_id         uuid NOT NULL REFERENCES companies(id),
  customer_id        uuid REFERENCES customers(id),
  title              varchar(200) NOT NULL,
  contact_name       varchar(160) NOT NULL,
  contact_phone      varchar(32),
  contact_email      varchar(254),
  source             varchar(24) NOT NULL DEFAULT 'OFFICE'
                     CHECK (source IN ('MARKETPLACE_INQUIRY','TRAVEL_REQUEST','PHONE','INSTAGRAM','WHATSAPP','OFFICE','OTHER')),
  status             varchar(24) NOT NULL DEFAULT 'NEW'
                     CHECK (status IN ('NEW','CONTACTED','REQUIREMENTS_DEFINED','OFFER_SENT','NEGOTIATION','WON','LOST')),
  lost_reason        varchar(30),
  lost_note          varchar(500),
  assigned_member_id uuid REFERENCES company_members(id),
  interest           text,
  destination        varchar(200),
  travelers          int,
  expected_date      date,
  amount             numeric(12,2),
  currency           varchar(3) REFERENCES currencies(code),
  tour_id            uuid REFERENCES tours(id),
  travel_request_id  uuid,
  booking_id         uuid,
  next_follow_up_at  timestamptz,
  follow_up_reminded_at timestamptz,
  position           double precision NOT NULL DEFAULT 0,
  closed_at          timestamptz,
  created_by         uuid,
  created_at         timestamptz NOT NULL DEFAULT now(),
  updated_at         timestamptz NOT NULL DEFAULT now(),
  version            bigint NOT NULL DEFAULT 0
);
CREATE INDEX ix_leads_pipeline ON leads (company_id, status, position);
CREATE INDEX ix_leads_assignee ON leads (assigned_member_id, status);
CREATE INDEX ix_leads_followup ON leads (next_follow_up_at) WHERE status NOT IN ('WON','LOST');
CREATE INDEX ix_leads_customer ON leads (customer_id);

CREATE TABLE lead_activities (
  id         uuid PRIMARY KEY,
  lead_id    uuid NOT NULL REFERENCES leads(id) ON DELETE CASCADE,
  company_id uuid NOT NULL,
  kind       varchar(20) NOT NULL CHECK (kind IN ('NOTE','CALL','MESSAGE','MEETING','STATUS_CHANGE','ASSIGNMENT','QUOTATION','SYSTEM')),
  body       text,
  actor_user_id uuid,
  created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_lead_activities ON lead_activities (lead_id, created_at DESC);

CREATE TABLE tasks (
  id            uuid PRIMARY KEY,
  company_id    uuid NOT NULL REFERENCES companies(id),
  title         varchar(200) NOT NULL,
  description   text,
  priority      varchar(8) NOT NULL DEFAULT 'MEDIUM' CHECK (priority IN ('LOW','MEDIUM','HIGH')),
  assignee_member_id uuid REFERENCES company_members(id),
  due_at        timestamptz,
  completed_at  timestamptz,
  lead_id       uuid REFERENCES leads(id) ON DELETE CASCADE,
  customer_id   uuid REFERENCES customers(id) ON DELETE CASCADE,
  booking_id    uuid,
  reminded_at   timestamptz,
  created_by    uuid,
  created_at    timestamptz NOT NULL DEFAULT now(),
  updated_at    timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_tasks_company ON tasks (company_id, completed_at, due_at);
CREATE INDEX ix_tasks_assignee ON tasks (assignee_member_id, completed_at, due_at);
CREATE INDEX ix_tasks_lead ON tasks (lead_id);

-- ===== Bookings =====
CREATE SEQUENCE booking_code_seq START 100001;

CREATE TABLE bookings (
  id                 uuid PRIMARY KEY,
  code               varchar(20) NOT NULL UNIQUE,
  company_id         uuid NOT NULL REFERENCES companies(id),
  source             varchar(20) NOT NULL
                     CHECK (source IN ('MARKETPLACE','PHONE','INSTAGRAM','WHATSAPP','OFFICE','TRAVEL_REQUEST','QUOTATION','OTHER')),
  status             varchar(24) NOT NULL DEFAULT 'NEW'
                     CHECK (status IN ('NEW','PENDING_CONFIRMATION','CONFIRMED','IN_PROGRESS','COMPLETED','CANCELLED','REJECTED','EXPIRED')),
  payment_status     varchar(20) NOT NULL DEFAULT 'UNPAID'
                     CHECK (payment_status IN ('UNPAID','PARTIALLY_PAID','PAID','REFUND_PENDING','PARTIALLY_REFUNDED','REFUNDED')),
  customer_id        uuid NOT NULL REFERENCES customers(id),
  account_user_id    uuid REFERENCES users(id),
  tour_id            uuid REFERENCES tours(id),
  departure_id       uuid REFERENCES tour_departures(id),
  room_option_id     uuid REFERENCES room_options(id),
  service_title      varchar(250) NOT NULL,
  service_date       date,
  service_end_date   date,
  currency           varchar(3) NOT NULL REFERENCES currencies(code),
  adults             int NOT NULL DEFAULT 0,
  children           int NOT NULL DEFAULT 0,
  infants            int NOT NULL DEFAULT 0,
  seats              int NOT NULL DEFAULT 0,
  packages           int,
  subtotal           numeric(12,2) NOT NULL,
  discount           numeric(12,2) NOT NULL DEFAULT 0,
  total              numeric(12,2) NOT NULL CHECK (total >= 0),
  paid_amount        numeric(12,2) NOT NULL DEFAULT 0,
  refunded_amount    numeric(12,2) NOT NULL DEFAULT 0,
  commission_percent numeric(5,2) NOT NULL DEFAULT 0,
  commission_amount  numeric(12,2) NOT NULL DEFAULT 0,
  contact_name       varchar(160) NOT NULL,
  contact_phone      varchar(32),
  contact_email      varchar(254),
  customer_note      text,
  internal_note      text,
  hold_expires_at    timestamptz,
  expiry_reminded_at timestamptz,
  assigned_member_id uuid REFERENCES company_members(id),
  cancel_reason      text,
  quotation_id       uuid,
  travel_request_id  uuid,
  lead_id            uuid,
  confirmed_at       timestamptz,
  completed_at       timestamptz,
  cancelled_at       timestamptz,
  created_by         uuid,
  created_at         timestamptz NOT NULL DEFAULT now(),
  updated_at         timestamptz NOT NULL DEFAULT now(),
  version            bigint NOT NULL DEFAULT 0
);
CREATE INDEX ix_bookings_company ON bookings (company_id, created_at DESC);
CREATE INDEX ix_bookings_company_status ON bookings (company_id, status, created_at DESC);
CREATE INDEX ix_bookings_customer ON bookings (customer_id);
CREATE INDEX ix_bookings_account ON bookings (account_user_id, created_at DESC) WHERE account_user_id IS NOT NULL;
CREATE INDEX ix_bookings_tour ON bookings (tour_id);
CREATE INDEX ix_bookings_departure ON bookings (departure_id);
CREATE INDEX ix_bookings_hold ON bookings (hold_expires_at) WHERE status IN ('NEW','PENDING_CONFIRMATION');
CREATE INDEX ix_bookings_service_date ON bookings (company_id, service_date);
CREATE INDEX ix_bookings_phone ON bookings (contact_phone);
CREATE INDEX ix_bookings_email ON bookings (lower(contact_email));

CREATE TABLE booking_items (
  id          uuid PRIMARY KEY,
  booking_id  uuid NOT NULL REFERENCES bookings(id) ON DELETE CASCADE,
  kind        varchar(10) NOT NULL CHECK (kind IN ('ADULT','CHILD','INFANT','PACKAGE','EXTRA','DISCOUNT')),
  description varchar(250) NOT NULL,
  quantity    int NOT NULL DEFAULT 1,
  unit_price  numeric(12,2) NOT NULL,
  total       numeric(12,2) NOT NULL
);
CREATE INDEX ix_booking_items ON booking_items (booking_id);

CREATE TABLE booking_travelers (
  id                  uuid PRIMARY KEY,
  booking_id          uuid NOT NULL REFERENCES bookings(id) ON DELETE CASCADE,
  full_name           varchar(160) NOT NULL,
  passenger_type      varchar(8) NOT NULL DEFAULT 'ADULT' CHECK (passenger_type IN ('ADULT','CHILD','INFANT')),
  birth_date          date,
  gender              varchar(8),
  citizenship         varchar(60),
  passport_number_enc varchar(300),
  passport_expiry     date,
  is_lead             boolean NOT NULL DEFAULT false,
  created_at          timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_booking_travelers ON booking_travelers (booking_id);

CREATE TABLE booking_events (
  id            uuid PRIMARY KEY,
  booking_id    uuid NOT NULL REFERENCES bookings(id) ON DELETE CASCADE,
  kind          varchar(20) NOT NULL CHECK (kind IN ('CREATED','STATUS','PAYMENT','REFUND','NOTE','ASSIGNMENT','DOCUMENT','TRAVELERS','SYSTEM')),
  from_status   varchar(24),
  to_status     varchar(24),
  body          text,
  actor_user_id uuid,
  actor_label   varchar(60),
  created_at    timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_booking_events ON booking_events (booking_id, created_at);

CREATE TABLE booking_documents (
  id         uuid PRIMARY KEY,
  booking_id uuid NOT NULL REFERENCES bookings(id) ON DELETE CASCADE,
  file_id    uuid NOT NULL REFERENCES file_assets(id),
  kind       varchar(20) NOT NULL DEFAULT 'OTHER' CHECK (kind IN ('CONTRACT','TICKET','VOUCHER','VISA','INSURANCE','INVOICE','OTHER')),
  note       varchar(300),
  created_by uuid,
  created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_booking_documents ON booking_documents (booking_id);

CREATE TABLE inventory_holds (
  id             uuid PRIMARY KEY,
  booking_id     uuid NOT NULL UNIQUE REFERENCES bookings(id) ON DELETE CASCADE,
  departure_id   uuid NOT NULL REFERENCES tour_departures(id),
  seats          int NOT NULL CHECK (seats > 0),
  status         varchar(10) NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE','CONFIRMED','RELEASED')),
  expires_at     timestamptz,
  release_reason varchar(20),
  created_at     timestamptz NOT NULL DEFAULT now(),
  released_at    timestamptz
);
CREATE INDEX ix_holds_departure ON inventory_holds (departure_id, status);

CREATE TABLE payments (
  id          uuid PRIMARY KEY,
  company_id  uuid NOT NULL REFERENCES companies(id),
  booking_id  uuid NOT NULL REFERENCES bookings(id),
  amount      numeric(12,2) NOT NULL CHECK (amount > 0),
  currency    varchar(3) NOT NULL REFERENCES currencies(code),
  method      varchar(16) NOT NULL CHECK (method IN ('CASH','BANK_TRANSFER','CARD_POS','OTHER')),
  paid_at     timestamptz NOT NULL,
  reference   varchar(120),
  note        varchar(500),
  recorded_by uuid,
  voided_at   timestamptz,
  voided_by   uuid,
  void_reason varchar(300),
  created_at  timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_payments_booking ON payments (booking_id);
CREATE INDEX ix_payments_company ON payments (company_id, paid_at DESC) WHERE voided_at IS NULL;

CREATE TABLE refunds (
  id          uuid PRIMARY KEY,
  company_id  uuid NOT NULL REFERENCES companies(id),
  booking_id  uuid NOT NULL REFERENCES bookings(id),
  amount      numeric(12,2) NOT NULL CHECK (amount > 0),
  currency    varchar(3) NOT NULL REFERENCES currencies(code),
  status      varchar(10) NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING','COMPLETED','CANCELLED')),
  method      varchar(16) CHECK (method IN ('CASH','BANK_TRANSFER','CARD_POS','OTHER')),
  reason      varchar(500),
  refunded_at timestamptz,
  recorded_by uuid,
  created_at  timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_refunds_booking ON refunds (booking_id);
CREATE INDEX ix_refunds_company ON refunds (company_id, created_at DESC);

ALTER TABLE leads ADD CONSTRAINT fk_leads_booking FOREIGN KEY (booking_id) REFERENCES bookings(id);
ALTER TABLE tasks ADD CONSTRAINT fk_tasks_booking FOREIGN KEY (booking_id) REFERENCES bookings(id) ON DELETE CASCADE;
