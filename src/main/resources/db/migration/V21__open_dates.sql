-- A service need not have fixed dates. A tour may carry one "standing" departure without a date: it holds the prices,
-- takes no seat accounting, and customers send a request with an optional preferred date.
ALTER TABLE tour_departures ALTER COLUMN departure_date DROP NOT NULL;
CREATE UNIQUE INDEX ux_standing_departure ON tour_departures (tour_id) WHERE departure_date IS NULL;
