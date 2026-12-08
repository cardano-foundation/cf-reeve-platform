-- Co-signer transactions of a multi-signature attested report (LOB-2461).
--
-- A report that needs N signatures is published as N transactions: the report transaction itself
-- (blockchain_publisher_report_v2, first signer's label-170 ATTEST) plus one row here per other
-- signer. Each carries the SAME frozen label-1447 bytes and that signer's own label-170 ATTEST, so an
-- indexer lists every signer as an attestation of the same report version. Nobody signs again: each
-- co-signer's wallet already anchored the same root.
--
-- Keyed by a deterministic id (set id + signer AID) so a redelivered publish event never queues a
-- second transaction for the same signer.
--
-- No _aud counterpart: rows are a publication queue; the durable record is the transaction on-chain
-- plus keri_publishing_set_signature.

CREATE TABLE IF NOT EXISTS blockchain_publisher_report_cosignature (
    id VARCHAR(36) NOT NULL,
    organisation_id VARCHAR(255) NOT NULL,
    report_id VARCHAR(255) NOT NULL,
    -- The co-signer's KERI AID, also inside attestation.aid; here for lookups.
    aid VARCHAR(255) NOT NULL,
    -- The batch as this co-signer signed it: frozen bytes, root, and their payload SAID / KEL sequence.
    attestation JSONB NOT NULL,

    l1_transaction_hash CHAR(64),
    l1_absolute_slot BIGINT,
    l1_creation_slot BIGINT,
    l1_publish_status blockchain_publisher_blockchain_publish_status_type,
    l1_finality_score blockchain_publisher_finality_score_type,
    l1_publish_status_error_reason TEXT,
    l1_publish_retry SMALLINT,

    created_at TIMESTAMP WITHOUT TIME ZONE,
    updated_at TIMESTAMP WITHOUT TIME ZONE,
    locked_at TIMESTAMP WITHOUT TIME ZONE,

    PRIMARY KEY (id)
);

CREATE INDEX IF NOT EXISTS idx_blockchain_publisher_report_cosignature_org_status
ON blockchain_publisher_report_cosignature (organisation_id, l1_publish_status, created_at);

CREATE INDEX IF NOT EXISTS idx_blockchain_publisher_report_cosignature_report
ON blockchain_publisher_report_cosignature (report_id);
