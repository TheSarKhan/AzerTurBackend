CREATE TABLE expenses (
  id          uuid PRIMARY KEY,
  company_id  uuid NOT NULL REFERENCES companies(id),
  category    varchar(24) NOT NULL CHECK (category IN ('HOTEL','FLIGHT','TRANSFER','GUIDE','VISA_INSURANCE','ADVERTISING','SALARY','RENT','OTHER')),
  amount      numeric(12,2) NOT NULL CHECK (amount > 0),
  currency    varchar(3) NOT NULL REFERENCES currencies(code),
  incurred_on date NOT NULL,
  vendor      varchar(160),
  description varchar(500),
  booking_id  uuid REFERENCES bookings(id),
  recorded_by uuid,
  created_at  timestamptz NOT NULL DEFAULT now(),
  deleted_at  timestamptz
);
CREATE INDEX ix_expenses_company ON expenses (company_id, incurred_on DESC) WHERE deleted_at IS NULL;
CREATE INDEX ix_expenses_booking ON expenses (booking_id) WHERE booking_id IS NOT NULL;

CREATE TABLE commission_rules (
  id          uuid PRIMARY KEY,
  company_id  uuid REFERENCES companies(id) ON DELETE CASCADE,
  category_id uuid REFERENCES service_categories(id),
  percent     numeric(5,2) NOT NULL CHECK (percent >= 0 AND percent <= 100),
  active      boolean NOT NULL DEFAULT true,
  valid_from  date,
  valid_to    date,
  note        varchar(300),
  created_by  uuid,
  created_at  timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_commission_rules ON commission_rules (company_id, category_id) WHERE active;

CREATE TABLE settlements (
  id           uuid PRIMARY KEY,
  code         varchar(24) NOT NULL UNIQUE,
  company_id   uuid NOT NULL REFERENCES companies(id),
  currency     varchar(3) NOT NULL REFERENCES currencies(code),
  period_start date NOT NULL,
  period_end   date NOT NULL,
  total        numeric(12,2) NOT NULL DEFAULT 0,
  paid         numeric(12,2) NOT NULL DEFAULT 0,
  status       varchar(16) NOT NULL DEFAULT 'DRAFT' CHECK (status IN ('DRAFT','ISSUED','PARTIALLY_PAID','PAID','OVERDUE','DISPUTED','CANCELLED')),
  due_date     date,
  issued_at    timestamptz,
  paid_at      timestamptz,
  note         varchar(500),
  created_by   uuid,
  created_at   timestamptz NOT NULL DEFAULT now(),
  updated_at   timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_settlements_company ON settlements (company_id, period_end DESC);
CREATE INDEX ix_settlements_status ON settlements (status, due_date);
CREATE SEQUENCE settlement_code_seq START 1001;

CREATE TABLE commission_records (
  id            uuid PRIMARY KEY,
  company_id    uuid NOT NULL REFERENCES companies(id),
  booking_id    uuid NOT NULL UNIQUE REFERENCES bookings(id),
  currency      varchar(3) NOT NULL REFERENCES currencies(code),
  base_amount   numeric(12,2) NOT NULL,
  percent       numeric(5,2) NOT NULL,
  amount        numeric(12,2) NOT NULL,
  status        varchar(16) NOT NULL DEFAULT 'PENDING'
                CHECK (status IN ('PENDING','ACCRUED','PARTIALLY_PAID','PAID','OVERDUE','DISPUTED','REVERSED')),
  accrued_at    timestamptz,
  settlement_id uuid REFERENCES settlements(id),
  paid_amount   numeric(12,2) NOT NULL DEFAULT 0,
  dispute_note  varchar(500),
  created_at    timestamptz NOT NULL DEFAULT now(),
  updated_at    timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_commission_company ON commission_records (company_id, status);
CREATE INDEX ix_commission_settlement ON commission_records (settlement_id);
CREATE INDEX ix_commission_accrued ON commission_records (status, company_id, currency) WHERE settlement_id IS NULL;

CREATE TABLE settlement_payments (
  id            uuid PRIMARY KEY,
  settlement_id uuid NOT NULL REFERENCES settlements(id),
  amount        numeric(12,2) NOT NULL CHECK (amount > 0),
  paid_at       timestamptz NOT NULL,
  reference     varchar(120),
  note          varchar(300),
  recorded_by   uuid,
  created_at    timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_settlement_payments ON settlement_payments (settlement_id);
