-- Account management in the admin panel.
ALTER TABLE users ADD COLUMN deleted_at timestamptz;

INSERT INTO permissions (code, scope, module, description) VALUES
  ('platform.users.view', 'PLATFORM', 'users', 'İstifadəçi hesablarına baxış'),
  ('platform.users.manage', 'PLATFORM', 'users', 'İstifadəçi hesablarını idarə etmək');

-- Messages that piled up while delivery was off are out of date (their links have expired), so they must not go out now.
UPDATE email_outbox SET status = 'FAILED', last_error = 'Queued before e-mail delivery was switched on' WHERE status = 'PENDING';
