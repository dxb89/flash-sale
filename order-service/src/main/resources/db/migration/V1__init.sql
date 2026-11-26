-- The durable record of the sale (SPEC.md, Data model). Redis decides; the consumer and the reconciler record.
-- Applied migrations are never edited (CLAUDE.md, Invariant 10): change the schema with a new V file.

CREATE TABLE reservation (
  id         uuid PRIMARY KEY,
  user_id    text NOT NULL,
  status     text NOT NULL CHECK (status IN ('reserved', 'paid', 'released')),
  expires_at timestamptz,
  version    int NOT NULL DEFAULT 0
);

-- One unit per user (Invariant 4): a user may hold again after a release, but pays at most once.
CREATE UNIQUE INDEX reservation_one_paid_per_user ON reservation (user_id) WHERE status = 'paid';

CREATE TABLE orders (
  id             uuid PRIMARY KEY,
  reservation_id uuid NOT NULL UNIQUE REFERENCES reservation (id),
  status         text NOT NULL CHECK (status IN ('paid')),
  payment_ref    text,
  paid_at        timestamptz
);

-- Every applied event, so a redelivery is skipped (insert ON CONFLICT DO NOTHING, one transaction per event).
CREATE TABLE processed_events (
  event_id     uuid PRIMARY KEY,
  processed_at timestamptz NOT NULL
);

-- Values the database needs from config; order-service writes sale_stock (SALE_STOCK) at startup.
CREATE TABLE sale_settings (
  name  text PRIMARY KEY,
  value bigint NOT NULL
);

-- The final backstop: no paid order past the sale stock, even if every other guard failed. The advisory lock
-- serializes paid inserts, so two concurrent transactions cannot both see room for the last unit.
CREATE FUNCTION orders_backstop() RETURNS trigger
LANGUAGE plpgsql AS $$
DECLARE
  sale_stock bigint;
  paid       bigint;
BEGIN
  PERFORM pg_advisory_xact_lock(hashtext('orders_backstop'));
  SELECT value INTO sale_stock FROM sale_settings WHERE name = 'sale_stock';
  IF sale_stock IS NULL THEN
    RAISE EXCEPTION 'orders backstop: sale_stock is not set' USING ERRCODE = 'check_violation';
  END IF;
  SELECT count(*) INTO paid FROM orders WHERE status = 'paid';
  IF paid >= sale_stock THEN
    RAISE EXCEPTION 'orders backstop: % paid orders already, the sale stock is %', paid, sale_stock
      USING ERRCODE = 'check_violation';
  END IF;
  RETURN NEW;
END
$$;

CREATE TRIGGER orders_backstop
  BEFORE INSERT ON orders
  FOR EACH ROW WHEN (NEW.status = 'paid')
  EXECUTE FUNCTION orders_backstop();
