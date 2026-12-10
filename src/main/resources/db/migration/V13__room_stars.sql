-- Package tours offer several hotels as room options; each hotel has its own star rating.
ALTER TABLE room_options ADD COLUMN stars SMALLINT CHECK (stars BETWEEN 1 AND 5);
