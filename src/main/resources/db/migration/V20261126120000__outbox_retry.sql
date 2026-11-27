-- Backoff for the outbox worker: a failed send is retried later, not on the next poll.
ALTER TABLE outbox
    ADD COLUMN attempts int NOT NULL DEFAULT 0,
    ADD COLUMN next_attempt_at timestamptz NOT NULL DEFAULT now();
