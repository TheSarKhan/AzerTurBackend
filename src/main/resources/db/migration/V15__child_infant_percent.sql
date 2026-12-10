-- What a child or an infant pays, as a share of the chosen room's adult price, when no amount is listed for them.
ALTER TABLE tours ADD COLUMN child_percent integer CHECK (child_percent BETWEEN 0 AND 100);
ALTER TABLE tours ADD COLUMN infant_percent integer CHECK (infant_percent BETWEEN 0 AND 100);
