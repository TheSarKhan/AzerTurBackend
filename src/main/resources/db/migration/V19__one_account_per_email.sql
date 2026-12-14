-- One e-mail address is one account of one kind. Where an address had several, the admin account stays, then the company
-- one, then the customer one; the others are anonymised the same way an administrator deletes a person, so their bookings remain.
CREATE TEMPORARY TABLE extra_accounts ON COMMIT DROP AS
SELECT id FROM (
  SELECT id, row_number() OVER (PARTITION BY lower(email) ORDER BY CASE user_type WHEN 'ADMIN' THEN 1 WHEN 'BUSINESS' THEN 2 ELSE 3 END, created_at) AS n
  FROM users) ranked
WHERE n > 1;

DELETE FROM refresh_tokens WHERE user_id IN (SELECT id FROM extra_accounts);
DELETE FROM user_tokens WHERE user_id IN (SELECT id FROM extra_accounts);
DELETE FROM notifications WHERE user_id IN (SELECT id FROM extra_accounts);
DELETE FROM favorites WHERE user_id IN (SELECT id FROM extra_accounts);
UPDATE company_members SET status = 'DISABLED', updated_at = now() WHERE user_id IN (SELECT id FROM extra_accounts);
UPDATE users SET email = 'deleted-' || id || '@deleted.invalid', full_name = 'Silinmiş istifadəçi', phone = NULL, password_hash = NULL,
  google_sub = NULL, avatar_file_id = NULL, mfa_enabled = false, mfa_secret_enc = NULL, email_verified_at = NULL,
  status = 'DISABLED', deleted_at = now(), updated_at = now()
WHERE id IN (SELECT id FROM extra_accounts);

DROP INDEX ux_users_email_type;
CREATE UNIQUE INDEX ux_users_email ON users (lower(email));
DROP INDEX ux_users_google_sub;
CREATE UNIQUE INDEX ux_users_google_sub ON users (google_sub) WHERE google_sub IS NOT NULL;
