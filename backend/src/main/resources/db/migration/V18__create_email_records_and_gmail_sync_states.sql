-- Day 17, phase 2: Gmail metadata sync (PO decisions D1, D2-A, D3, D4, D7; 2026-12-14).
-- Two new tables only: no existing table, row or constraint is changed.
-- Rollback (PO): see docs/migrations/V18-email-records-and-gmail-sync-states.md.

-- One row per Gmail message of one connection and one Google identity (D1).
-- Metadata only (D4): no body, snippet, attachments, To/Cc or other headers.
CREATE TABLE email_records (
    id UUID PRIMARY KEY,
    connected_account_id UUID NOT NULL,
    provider_account_id VARCHAR(255) NOT NULL,
    gmail_message_id VARCHAR(64) NOT NULL,
    gmail_thread_id VARCHAR(64) NOT NULL,
    internal_date TIMESTAMPTZ NOT NULL,
    from_address VARCHAR(320),
    from_name VARCHAR(255),
    subject VARCHAR(998),
    gmail_label_ids TEXT[] NOT NULL DEFAULT '{}',
    synced_at TIMESTAMPTZ NOT NULL,

    CONSTRAINT fk_email_records_connected_account
        FOREIGN KEY (connected_account_id) REFERENCES connected_accounts (id) ON DELETE CASCADE,
    -- Gmail message ids are unique only inside one mailbox: never the key on their own.
    CONSTRAINT ux_email_records_account_identity_message
        UNIQUE (connected_account_id, provider_account_id, gmail_message_id)
);

-- List per connection and identity, newest first; also serves the per-connection purge.
CREATE INDEX ix_email_records_account_identity_date
    ON email_records (connected_account_id, provider_account_id, internal_date DESC);

-- Daily retention purge across all connections (D3, D6).
CREATE INDEX ix_email_records_internal_date
    ON email_records (internal_date);

-- Sync state, one row per connection (D7). provider_account_id guards against reusing the
-- historyId of a previous Google identity.
CREATE TABLE gmail_sync_states (
    connected_account_id UUID PRIMARY KEY,
    provider_account_id VARCHAR(255) NOT NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'IDLE',
    history_id VARCHAR(32),
    started_at TIMESTAMPTZ,
    finished_at TIMESTAMPTZ,
    last_success_at TIMESTAMPTZ,
    last_mode VARCHAR(20),
    last_processed INTEGER NOT NULL DEFAULT 0,
    last_inserted INTEGER NOT NULL DEFAULT 0,
    last_duplicates INTEGER NOT NULL DEFAULT 0,
    last_deleted INTEGER NOT NULL DEFAULT 0,
    last_errors INTEGER NOT NULL DEFAULT 0,
    last_limit_reached BOOLEAN NOT NULL DEFAULT FALSE,
    last_error_code VARCHAR(40),
    updated_at TIMESTAMPTZ NOT NULL,

    CONSTRAINT fk_gmail_sync_states_connected_account
        FOREIGN KEY (connected_account_id) REFERENCES connected_accounts (id) ON DELETE CASCADE,
    CONSTRAINT ck_gmail_sync_states_status
        CHECK (status IN ('IDLE', 'RUNNING', 'SUCCEEDED', 'FAILED')),
    CONSTRAINT ck_gmail_sync_states_mode
        CHECK (last_mode IS NULL OR last_mode IN ('FULL', 'INCREMENTAL')),
    CONSTRAINT ck_gmail_sync_states_running_started
        CHECK (status <> 'RUNNING' OR started_at IS NOT NULL),
    CONSTRAINT ck_gmail_sync_states_counts
        CHECK (
            last_processed >= 0
            AND last_inserted >= 0
            AND last_duplicates >= 0
            AND last_deleted >= 0
            AND last_errors >= 0
        )
);
