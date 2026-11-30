-- Idempotency keys become per-user instead of global.
-- A key is only unique for the account that submitted it, so two customers can
-- safely pick the same key (e.g. "order-req-1") without seeing each other's orders.

ALTER TABLE idempotency_keys
    ADD COLUMN user_id BIGINT REFERENCES users(id) ON DELETE CASCADE;

-- Backfill from the order each key produced (orders.user_id is set since V5).
UPDATE idempotency_keys ik
SET user_id = o.user_id
FROM orders o
WHERE o.id = ik.order_id;

-- Anonymous pre-V5 orders have no owner, so their replay records can never be
-- matched to an authenticated caller anymore. Drop them instead of keeping
-- unreliable global keys around.
DELETE FROM idempotency_keys WHERE user_id IS NULL;

ALTER TABLE idempotency_keys ALTER COLUMN user_id SET NOT NULL;

-- Postgres auto-named the old global UNIQUE (idempotency_key) constraint.
ALTER TABLE idempotency_keys
    DROP CONSTRAINT IF EXISTS idempotency_keys_idempotency_key_key;

ALTER TABLE idempotency_keys
    ADD CONSTRAINT uq_idempotency_keys_user_key UNIQUE (user_id, idempotency_key);
