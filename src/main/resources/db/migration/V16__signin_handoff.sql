-- A one-time code that carries a company sign-in from the marketplace window to the company panel.
ALTER TABLE user_tokens DROP CONSTRAINT user_tokens_kind_check;
ALTER TABLE user_tokens ADD CONSTRAINT user_tokens_kind_check CHECK (kind IN ('EMAIL_VERIFY','PASSWORD_RESET','INVITE','HANDOFF'));
