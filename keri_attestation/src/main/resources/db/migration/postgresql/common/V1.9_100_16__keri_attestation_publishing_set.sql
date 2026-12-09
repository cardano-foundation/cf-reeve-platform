-- vLEI attestation epic (LOB-2455): publishing sets. One row per Publish & Attest click; the wallet
-- signs the set's Merkle root once for all of its publish batches (one batch = one Cardano tx).
-- Module-agnostic: Reports today, Project Reporting event sets and Ledger batches later.
-- Like keri_attestation_ceremony, no FK to the records or the ceremony: a set outlives both.
CREATE TABLE IF NOT EXISTS keri_publishing_set (
    id VARCHAR(36) PRIMARY KEY,
    organisation_id VARCHAR(255) NOT NULL,
    module VARCHAR(64) NOT NULL,
    state VARCHAR(32) NOT NULL,
    record_count INT NOT NULL,
    batch_count INT NOT NULL,
    root VARCHAR(255) NOT NULL,
    metadata_label VARCHAR(32) NOT NULL,
    created_by VARCHAR(255) NOT NULL,
    -- the Publish & Attest click, written into every frozen manifest
    submitted_at TIMESTAMP WITHOUT TIME ZONE NOT NULL,
    expires_at TIMESTAMP WITHOUT TIME ZONE NOT NULL,
    ceremony_id VARCHAR(36),
    attester_aid VARCHAR(255),
    payload_said VARCHAR(255),
    kel_sequence VARCHAR(64),
    signed_at TIMESTAMP WITHOUT TIME ZONE,
    released_at TIMESTAMP WITHOUT TIME ZONE
);

CREATE INDEX IF NOT EXISTS idx_keri_publishing_set_org ON keri_publishing_set (organisation_id);

-- One frozen publish batch. metadata_cbor is the exact label-1447 payload that will go on-chain.
CREATE TABLE IF NOT EXISTS keri_publishing_set_batch (
    id VARCHAR(36) PRIMARY KEY,
    set_id VARCHAR(36) NOT NULL REFERENCES keri_publishing_set (id) ON DELETE CASCADE,
    batch_index INT NOT NULL,
    record_ids JSONB NOT NULL,
    metadata_cbor BYTEA NOT NULL,
    leaf_digest VARCHAR(255) NOT NULL,
    CONSTRAINT uq_keri_publishing_set_batch UNIQUE (set_id, batch_index)
);

-- Record locks (decision D8). The partial unique index is the cross-pod arbiter: a record can be in at
-- most one active set.
CREATE TABLE IF NOT EXISTS keri_publishing_set_record (
    id VARCHAR(36) PRIMARY KEY,
    set_id VARCHAR(36) NOT NULL REFERENCES keri_publishing_set (id) ON DELETE CASCADE,
    module VARCHAR(64) NOT NULL,
    record_id VARCHAR(255) NOT NULL,
    active BOOLEAN NOT NULL
);

CREATE UNIQUE INDEX IF NOT EXISTS uq_keri_publishing_set_record_active
    ON keri_publishing_set_record (module, record_id) WHERE active;
CREATE INDEX IF NOT EXISTS idx_keri_publishing_set_record_set ON keri_publishing_set_record (set_id);
