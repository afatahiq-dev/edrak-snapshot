-- An outbox event whose projection keeps failing used to be retried on every
-- pass, once a second, for ever: no backoff, no ceiling, and nothing set it
-- aside. A hundred of them filled the scheduled drain's batch, which always
-- reads the oldest pending window, and projection stopped for everything
-- behind them.
--
-- next_attempt_at: a failed event waits, longer after each failure, before the
--                  scheduled drain tries it again.
-- parked_at:       after edrak.projection.retry.max-attempts failures it is set
--                  aside. It stays unpublished - canonical truth is untouched
--                  and the index is still behind - and stays in the lag metric,
--                  but it no longer occupies the drain. A validator puts it back
--                  (POST /api/v1/admin/projections/outbox/parked/retry).
ALTER TABLE outbox_event
    ADD COLUMN next_attempt_at TIMESTAMP WITH TIME ZONE,
    ADD COLUMN parked_at       TIMESTAMP WITH TIME ZONE;

CREATE INDEX ix_outbox_event_ready
    ON outbox_event (sequence_no)
    WHERE published_at IS NULL AND parked_at IS NULL;

CREATE INDEX ix_outbox_event_parked
    ON outbox_event (parked_at)
    WHERE published_at IS NULL AND parked_at IS NOT NULL;
