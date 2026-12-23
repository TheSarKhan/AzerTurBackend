-- QR tickets: one per person of a confirmed booking, checked in at the door or on the bus from the business panel.
ALTER TABLE bookings ADD COLUMN ticket_key varchar(32) UNIQUE;

CREATE TABLE tickets (
  id          uuid PRIMARY KEY,
  code        varchar(24) NOT NULL UNIQUE,
  company_id  uuid NOT NULL REFERENCES companies(id),
  booking_id  uuid NOT NULL REFERENCES bookings(id) ON DELETE CASCADE,
  seq         int NOT NULL,
  holder_name varchar(160),
  status      varchar(10) NOT NULL DEFAULT 'ISSUED' CHECK (status IN ('ISSUED','USED','VOID')),
  used_at     timestamptz,
  used_by     uuid REFERENCES users(id),
  created_at  timestamptz NOT NULL DEFAULT now(),
  UNIQUE (booking_id, seq)
);
CREATE INDEX ix_qr_tickets_company ON tickets (company_id, status);

CREATE TABLE ticket_scans (
  id         uuid PRIMARY KEY,
  company_id uuid NOT NULL REFERENCES companies(id),
  ticket_id  uuid REFERENCES tickets(id) ON DELETE SET NULL,
  booking_id uuid REFERENCES bookings(id) ON DELETE SET NULL,
  result     varchar(16) NOT NULL CHECK (result IN ('OK','ALREADY_USED','VOID','NOT_FOUND')),
  user_id    uuid REFERENCES users(id),
  created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_qr_ticket_scans ON ticket_scans (company_id, created_at DESC);

INSERT INTO permissions (code, scope, module, description) VALUES
  ('tickets.view','COMPANY','tickets','Biletlərə baxış'),
  ('tickets.manage','COMPANY','tickets','Bilet yaratmaq, göndərmək, ləğv etmək'),
  ('tickets.scan','COMPANY','tickets','QR biletləri skan etmək');

-- Owners and managers get everything, operators and sales can see and send, the others get nothing new.
-- Every company has its own copy of the roles, so the templates and all the copies are updated together.
INSERT INTO role_permissions (role_id, permission_code)
SELECT r.id, p.code FROM roles r CROSS JOIN permissions p
WHERE r.scope = 'COMPANY' AND r.code IN ('OWNER','MANAGER','OPERATOR') AND p.code IN ('tickets.view','tickets.manage','tickets.scan');
INSERT INTO role_permissions (role_id, permission_code)
SELECT r.id, p.code FROM roles r CROSS JOIN permissions p
WHERE r.scope = 'COMPANY' AND r.code = 'SALES' AND p.code IN ('tickets.view','tickets.manage');

-- Door staff: a role that only scans.
INSERT INTO roles (id, scope, company_id, code, name, description, is_system, is_template)
SELECT gen_random_uuid(), 'COMPANY', c.company_id, 'CHECKIN', 'Giriş işçisi', 'Yalnız QR biletləri skan edir', false, c.company_id IS NULL
FROM (SELECT NULL::uuid AS company_id UNION ALL SELECT id FROM companies) c;
INSERT INTO role_permissions (role_id, permission_code)
SELECT r.id, p.code FROM roles r CROSS JOIN permissions p
WHERE r.scope = 'COMPANY' AND r.code = 'CHECKIN' AND p.code IN ('tickets.scan','notifications.view');
