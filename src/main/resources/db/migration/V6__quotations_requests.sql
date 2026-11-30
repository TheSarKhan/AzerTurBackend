-- ===== Quotations =====
CREATE SEQUENCE quotation_code_seq START 1001;

CREATE TABLE quotations (
  id                 uuid PRIMARY KEY,
  code               varchar(20) NOT NULL UNIQUE,
  company_id         uuid NOT NULL REFERENCES companies(id),
  customer_id        uuid NOT NULL REFERENCES customers(id),
  lead_id            uuid REFERENCES leads(id) ON DELETE SET NULL,
  title              varchar(200) NOT NULL,
  status             varchar(12) NOT NULL DEFAULT 'DRAFT' CHECK (status IN ('DRAFT','SENT','VIEWED','ACCEPTED','REJECTED','EXPIRED','CONVERTED')),
  currency           varchar(3) NOT NULL REFERENCES currencies(code),
  notes              text,
  terms              text,
  valid_until        date,
  token_hash         varchar(64) UNIQUE,
  sent_at            timestamptz,
  viewed_at          timestamptz,
  decided_at         timestamptz,
  decision_note      varchar(1000),
  selected_option_id uuid,
  booking_id         uuid REFERENCES bookings(id),
  created_by         uuid,
  created_at         timestamptz NOT NULL DEFAULT now(),
  updated_at         timestamptz NOT NULL DEFAULT now(),
  version            bigint NOT NULL DEFAULT 0
);
CREATE INDEX ix_quotations_company ON quotations (company_id, created_at DESC);
CREATE INDEX ix_quotations_customer ON quotations (customer_id);
CREATE INDEX ix_quotations_lead ON quotations (lead_id);
CREATE INDEX ix_quotations_expiry ON quotations (valid_until) WHERE status IN ('SENT','VIEWED');

CREATE TABLE quotation_options (
  id           uuid PRIMARY KEY,
  quotation_id uuid NOT NULL REFERENCES quotations(id) ON DELETE CASCADE,
  position     int NOT NULL DEFAULT 0,
  title        varchar(200) NOT NULL,
  description  text,
  duration     varchar(80),
  tour_id      uuid REFERENCES tours(id) ON DELETE SET NULL,
  start_date   date,
  end_date     date,
  travelers    int,
  recommended  boolean NOT NULL DEFAULT false,
  total        numeric(12,2) NOT NULL DEFAULT 0
);
CREATE INDEX ix_quotation_options ON quotation_options (quotation_id, position);

CREATE TABLE quotation_items (
  id          uuid PRIMARY KEY,
  option_id   uuid NOT NULL REFERENCES quotation_options(id) ON DELETE CASCADE,
  position    int NOT NULL DEFAULT 0,
  description varchar(250) NOT NULL,
  quantity    int NOT NULL DEFAULT 1 CHECK (quantity > 0),
  unit_price  numeric(12,2) NOT NULL CHECK (unit_price >= 0),
  total       numeric(12,2) NOT NULL
);
CREATE INDEX ix_quotation_items ON quotation_items (option_id, position);

-- ===== Travel requests =====
CREATE SEQUENCE request_code_seq START 100001;

CREATE TABLE travel_requests (
  id                  uuid PRIMARY KEY,
  code                varchar(20) NOT NULL UNIQUE,
  user_id             uuid REFERENCES users(id),
  contact_name        varchar(160) NOT NULL,
  contact_phone       varchar(32) NOT NULL,
  contact_email       varchar(254),
  category_id         uuid NOT NULL REFERENCES service_categories(id),
  destination_country_id uuid REFERENCES countries(id),
  destination_city_id    uuid REFERENCES cities(id),
  destination_text    varchar(200),
  origin_city_id      uuid REFERENCES cities(id),
  origin_text         varchar(200),
  date_from           date,
  date_to             date,
  flexible_days       int NOT NULL DEFAULT 0,
  adults              int NOT NULL DEFAULT 1,
  children            int NOT NULL DEFAULT 0,
  infants             int NOT NULL DEFAULT 0,
  budget_min          numeric(12,2),
  budget_max          numeric(12,2),
  currency            varchar(3) REFERENCES currencies(code),
  hotel_stars_min     int,
  meal_plan           varchar(8),
  extras              text,
  notes               text,
  consent_share       boolean NOT NULL DEFAULT false,
  status              varchar(20) NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN','OFFERS_RECEIVED','OFFER_SELECTED','CONVERTED','CLOSED','EXPIRED')),
  selected_offer_id   uuid,
  booking_id          uuid REFERENCES bookings(id),
  access_hash         varchar(64) NOT NULL UNIQUE,
  expires_at          timestamptz NOT NULL,
  created_at          timestamptz NOT NULL DEFAULT now(),
  updated_at          timestamptz NOT NULL DEFAULT now(),
  version             bigint NOT NULL DEFAULT 0
);
CREATE INDEX ix_requests_user ON travel_requests (user_id, created_at DESC) WHERE user_id IS NOT NULL;
CREATE INDEX ix_requests_status ON travel_requests (status, created_at DESC);
CREATE INDEX ix_requests_expiry ON travel_requests (expires_at) WHERE status IN ('OPEN','OFFERS_RECEIVED');

CREATE TABLE request_assignments (
  id          uuid PRIMARY KEY,
  request_id  uuid NOT NULL REFERENCES travel_requests(id) ON DELETE CASCADE,
  company_id  uuid NOT NULL REFERENCES companies(id),
  status      varchar(10) NOT NULL DEFAULT 'ASSIGNED' CHECK (status IN ('ASSIGNED','VIEWED','DECLINED','OFFERED','CLOSED')),
  assigned_at timestamptz NOT NULL DEFAULT now(),
  viewed_at   timestamptz,
  UNIQUE (request_id, company_id)
);
CREATE INDEX ix_assignments_company ON request_assignments (company_id, status, assigned_at DESC);

CREATE TABLE request_offers (
  id          uuid PRIMARY KEY,
  request_id  uuid NOT NULL REFERENCES travel_requests(id) ON DELETE CASCADE,
  company_id  uuid NOT NULL REFERENCES companies(id),
  title       varchar(200) NOT NULL,
  description text,
  price       numeric(12,2) NOT NULL CHECK (price >= 0),
  currency    varchar(3) NOT NULL REFERENCES currencies(code),
  hotel_name  varchar(160),
  nights      int,
  inclusions  text,
  valid_until date,
  tour_id     uuid REFERENCES tours(id) ON DELETE SET NULL,
  status      varchar(10) NOT NULL DEFAULT 'SUBMITTED' CHECK (status IN ('SUBMITTED','SELECTED','REJECTED','WITHDRAWN','EXPIRED')),
  created_by  uuid,
  created_at  timestamptz NOT NULL DEFAULT now(),
  updated_at  timestamptz NOT NULL DEFAULT now(),
  UNIQUE (request_id, company_id)
);
CREATE INDEX ix_offers_request ON request_offers (request_id, status);
CREATE INDEX ix_offers_company ON request_offers (company_id, created_at DESC);

ALTER TABLE bookings ADD CONSTRAINT fk_bookings_quotation FOREIGN KEY (quotation_id) REFERENCES quotations(id);
ALTER TABLE bookings ADD CONSTRAINT fk_bookings_request FOREIGN KEY (travel_request_id) REFERENCES travel_requests(id);
ALTER TABLE leads ADD CONSTRAINT fk_leads_request FOREIGN KEY (travel_request_id) REFERENCES travel_requests(id);
