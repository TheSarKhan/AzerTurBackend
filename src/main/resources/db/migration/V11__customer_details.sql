ALTER TABLE users
  ADD COLUMN birth_date date,
  ADD COLUMN gender varchar(8) CHECK (gender IN ('MALE', 'FEMALE')),
  ADD COLUMN country varchar(80),
  ADD COLUMN city varchar(80);
