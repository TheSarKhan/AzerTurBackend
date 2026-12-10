-- A shared hotel directory: a hotel is entered once (photos, place on the map) and every company picks it from the list.
CREATE TABLE hotels (
  id                    UUID PRIMARY KEY,
  name                  VARCHAR(160) NOT NULL,
  search_text           VARCHAR(200) NOT NULL,
  city_id               UUID NOT NULL REFERENCES cities(id),
  stars                 SMALLINT CHECK (stars BETWEEN 1 AND 5),
  address               VARCHAR(300),
  latitude              NUMERIC(9,6) CHECK (latitude BETWEEN -90 AND 90),
  longitude             NUMERIC(9,6) CHECK (longitude BETWEEN -180 AND 180),
  created_by_company_id UUID NOT NULL REFERENCES companies(id),
  created_at            TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at            TIMESTAMPTZ NOT NULL DEFAULT now(),
  CHECK ((latitude IS NULL) = (longitude IS NULL)),
  UNIQUE (city_id, search_text)
);

CREATE TABLE hotel_photos (
  hotel_id UUID NOT NULL REFERENCES hotels(id) ON DELETE CASCADE,
  file_id  UUID NOT NULL REFERENCES file_assets(id),
  position INT NOT NULL,
  PRIMARY KEY (hotel_id, file_id)
);

ALTER TABLE tours ADD COLUMN hotel_id UUID REFERENCES hotels(id);
ALTER TABLE room_options ADD COLUMN hotel_id UUID REFERENCES hotels(id);
