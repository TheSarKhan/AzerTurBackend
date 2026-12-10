-- Customers may sign in with Google. The subject is Google's permanent id of the account; the e-mail can change.
ALTER TABLE users ADD COLUMN google_sub varchar(255);
CREATE UNIQUE INDEX ux_users_google_sub ON users (user_type, google_sub) WHERE google_sub IS NOT NULL;
