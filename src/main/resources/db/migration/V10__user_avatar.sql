-- Profile photo of a customer.
ALTER TABLE users ADD COLUMN avatar_file_id uuid REFERENCES file_assets(id);
