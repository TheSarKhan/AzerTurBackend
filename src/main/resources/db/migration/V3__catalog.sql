CREATE TABLE tours (
  id                  uuid PRIMARY KEY,
  company_id          uuid NOT NULL REFERENCES companies(id),
  category_id         uuid NOT NULL REFERENCES service_categories(id),
  title               varchar(200) NOT NULL,
  slug                varchar(160) NOT NULL UNIQUE,
  summary             varchar(500),
  description         text,
  country_id          uuid REFERENCES countries(id),
  city_id             uuid REFERENCES cities(id),
  origin_city_id      uuid REFERENCES cities(id),
  departure_point     varchar(200),
  duration_days       integer CHECK (duration_days BETWEEN 1 AND 90),
  duration_nights     integer CHECK (duration_nights BETWEEN 0 AND 90),
  currency            varchar(3) NOT NULL REFERENCES currencies(code),
  price_mode          varchar(12) NOT NULL DEFAULT 'PER_PERSON' CHECK (price_mode IN ('PER_PERSON','PER_PACKAGE')),
  discount_percent    numeric(5,2) NOT NULL DEFAULT 0 CHECK (discount_percent >= 0 AND discount_percent < 100),
  hotel_name          varchar(160),
  hotel_stars         integer CHECK (hotel_stars BETWEEN 1 AND 5),
  meal_plan           varchar(8) CHECK (meal_plan IN ('NONE','RO','BB','HB','FB','AI','UAI')),
  flight_info         text,
  baggage_info        text,
  transfer_included   boolean NOT NULL DEFAULT false,
  transfer_info       text,
  payment_terms       text,
  cancellation_terms  text,
  status              varchar(20) NOT NULL DEFAULT 'DRAFT'
                      CHECK (status IN ('DRAFT','PENDING_REVIEW','REVISION_REQUIRED','PUBLISHED','REJECTED','PAUSED','SOLD_OUT','EXPIRED','ARCHIVED')),
  status_reason       text,
  previous_status     varchar(20),
  unreviewed_changes  boolean NOT NULL DEFAULT false,
  cover_file_id       uuid REFERENCES file_assets(id) ON DELETE SET NULL,
  -- denormalised search fields, maintained by the application
  min_price           numeric(12,2),
  old_price           numeric(12,2),
  min_price_azn       numeric(12,2),
  next_departure      date,
  last_departure      date,
  seats_available     int NOT NULL DEFAULT 0,
  popularity          int NOT NULL DEFAULT 0,
  search_text         text NOT NULL DEFAULT '',
  published_at        timestamptz,
  submitted_at        timestamptz,
  created_by          uuid,
  created_at          timestamptz NOT NULL DEFAULT now(),
  updated_at          timestamptz NOT NULL DEFAULT now(),
  version             bigint NOT NULL DEFAULT 0
);
CREATE INDEX ix_tours_company ON tours (company_id, status, updated_at DESC);
CREATE INDEX ix_tours_search ON tours (status, category_id, country_id, city_id);
CREATE INDEX ix_tours_price ON tours (min_price_azn) WHERE status = 'PUBLISHED';
CREATE INDEX ix_tours_published ON tours (published_at DESC) WHERE status = 'PUBLISHED';
CREATE INDEX ix_tours_popularity ON tours (popularity DESC) WHERE status = 'PUBLISHED';
CREATE INDEX ix_tours_departure ON tours (next_departure) WHERE status = 'PUBLISHED';
CREATE INDEX ix_tours_text_trgm ON tours USING gin (search_text gin_trgm_ops);

CREATE TABLE room_options (
  id          uuid PRIMARY KEY,
  tour_id     uuid NOT NULL REFERENCES tours(id) ON DELETE CASCADE,
  name        varchar(120) NOT NULL,
  capacity    smallint NOT NULL DEFAULT 2,
  description varchar(300),
  position    smallint NOT NULL DEFAULT 0
);
CREATE INDEX ix_room_options_tour ON room_options (tour_id);

CREATE TABLE tour_departures (
  id             uuid PRIMARY KEY,
  tour_id        uuid NOT NULL REFERENCES tours(id) ON DELETE CASCADE,
  departure_date date NOT NULL,
  return_date    date,
  capacity       int NOT NULL CHECK (capacity >= 0),
  held           int NOT NULL DEFAULT 0 CHECK (held >= 0),
  confirmed      int NOT NULL DEFAULT 0 CHECK (confirmed >= 0),
  status         varchar(8) NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN','CLOSED')),
  note           varchar(300),
  created_at     timestamptz NOT NULL DEFAULT now(),
  updated_at     timestamptz NOT NULL DEFAULT now(),
  -- the database itself refuses overbooking, whatever the application does
  CONSTRAINT ck_departure_capacity CHECK (held + confirmed <= capacity),
  CHECK (return_date IS NULL OR return_date >= departure_date)
);
CREATE INDEX ix_departures_tour ON tour_departures (tour_id, departure_date);
CREATE INDEX ix_departures_date ON tour_departures (departure_date) WHERE status = 'OPEN';

CREATE TABLE departure_prices (
  id             uuid PRIMARY KEY,
  departure_id   uuid NOT NULL REFERENCES tour_departures(id) ON DELETE CASCADE,
  room_option_id uuid REFERENCES room_options(id) ON DELETE CASCADE,
  passenger_type varchar(8) NOT NULL CHECK (passenger_type IN ('ADULT','CHILD','INFANT','PACKAGE')),
  amount         numeric(12,2) NOT NULL CHECK (amount >= 0)
);
CREATE UNIQUE INDEX ux_departure_prices ON departure_prices (departure_id, COALESCE(room_option_id, '00000000-0000-0000-0000-000000000000'::uuid), passenger_type);

CREATE TABLE itinerary_days (
  id          uuid PRIMARY KEY,
  tour_id     uuid NOT NULL REFERENCES tours(id) ON DELETE CASCADE,
  day_number  smallint NOT NULL,
  title       varchar(200) NOT NULL,
  description text,
  meals       varchar(60),
  UNIQUE (tour_id, day_number)
);

CREATE TABLE tour_inclusions (
  id       uuid PRIMARY KEY,
  tour_id  uuid NOT NULL REFERENCES tours(id) ON DELETE CASCADE,
  kind     varchar(10) NOT NULL CHECK (kind IN ('INCLUDED','EXCLUDED')),
  text     varchar(300) NOT NULL,
  position smallint NOT NULL DEFAULT 0
);
CREATE INDEX ix_inclusions_tour ON tour_inclusions (tour_id);

CREATE TABLE tour_media (
  id       uuid PRIMARY KEY,
  tour_id  uuid NOT NULL REFERENCES tours(id) ON DELETE CASCADE,
  file_id  uuid NOT NULL REFERENCES file_assets(id),
  alt      varchar(200),
  position smallint NOT NULL DEFAULT 0
);
CREATE INDEX ix_tour_media_tour ON tour_media (tour_id, position);

CREATE TABLE moderation_requests (
  id           uuid PRIMARY KEY,
  target_type  varchar(10) NOT NULL CHECK (target_type IN ('TOUR')),
  target_id    uuid NOT NULL,
  company_id   uuid NOT NULL REFERENCES companies(id),
  status       varchar(20) NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING','APPROVED','REJECTED','REVISION_REQUIRED','CANCELLED')),
  resubmission boolean NOT NULL DEFAULT false,
  submitted_by uuid,
  submitted_at timestamptz NOT NULL DEFAULT now(),
  reviewed_by  uuid,
  reviewed_at  timestamptz,
  reason       text
);
CREATE INDEX ix_moderation_status ON moderation_requests (status, submitted_at);
CREATE INDEX ix_moderation_target ON moderation_requests (target_type, target_id, submitted_at DESC);
CREATE INDEX ix_moderation_company ON moderation_requests (company_id, submitted_at DESC);

CREATE TABLE favorites (
  user_id    uuid NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  tour_id    uuid NOT NULL REFERENCES tours(id) ON DELETE CASCADE,
  created_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (user_id, tour_id)
);

CREATE TABLE promotions (
  id            uuid PRIMARY KEY,
  kind          varchar(20) NOT NULL CHECK (kind IN ('FEATURED_TOUR','SPONSORED_SEARCH','HOME_BANNER','COMPANY_PLACEMENT')),
  company_id    uuid REFERENCES companies(id) ON DELETE CASCADE,
  tour_id       uuid REFERENCES tours(id) ON DELETE CASCADE,
  title         varchar(200),
  subtitle      varchar(300),
  image_file_id uuid REFERENCES file_assets(id) ON DELETE SET NULL,
  link_url      varchar(300),
  starts_at     timestamptz NOT NULL,
  ends_at       timestamptz NOT NULL CHECK (ends_at > starts_at),
  priority      int NOT NULL DEFAULT 0,
  status        varchar(8) NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('DRAFT','ACTIVE','PAUSED','ENDED')),
  price         numeric(12,2),
  currency      varchar(3) REFERENCES currencies(code),
  note          text,
  created_by    uuid,
  created_at    timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_promotions_active ON promotions (kind, status, starts_at, ends_at);
CREATE INDEX ix_promotions_tour ON promotions (tour_id) WHERE tour_id IS NOT NULL;
