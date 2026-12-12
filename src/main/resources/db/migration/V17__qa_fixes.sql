-- A request awaiting the company's answer no longer takes seats; they are taken on confirmation.
UPDATE tour_departures SET held = 0 WHERE held <> 0;

-- Customers' phone numbers and e-mail addresses are hidden from accountants.
INSERT INTO permissions (code, scope, module, description) VALUES ('customers.contact', 'COMPANY', 'customers', 'Müştərinin telefon və e-poçtunu görmək');
INSERT INTO role_permissions (role_id, permission_code)
SELECT DISTINCT rp.role_id, 'customers.contact' FROM role_permissions rp JOIN roles r ON r.id = rp.role_id
WHERE rp.permission_code IN ('customers.view', 'bookings.view') AND r.code IS DISTINCT FROM 'ACCOUNTANT';

-- Only the owner invites or changes team members. Every company has its own copy of the roles, so the
-- manager role is corrected in the template and in all the copies.
DELETE FROM role_permissions WHERE permission_code IN ('employees.invite', 'employees.update')
  AND role_id IN (SELECT id FROM roles WHERE scope = 'COMPANY' AND code = 'MANAGER');

-- Approved companies whose history never recorded the approval.
INSERT INTO company_status_history (id, company_id, from_status, to_status, created_at)
SELECT gen_random_uuid(), c.id, 'DRAFT', 'APPROVED', COALESCE(c.approved_at, now()) FROM companies c
WHERE c.status = 'APPROVED' AND NOT EXISTS (SELECT 1 FROM company_status_history h WHERE h.company_id = c.id AND h.to_status = 'APPROVED');
