-- LOB-2534: the Cardano transactions of an attested report, one per signer (the report itself and each
-- co-signer), with where it landed. Kept up to date from the publisher's ledger updates.
CREATE TABLE IF NOT EXISTS report_attestation_transaction (
    report_id VARCHAR(255) NOT NULL,
    signer_aid VARCHAR(255) NOT NULL,
    tx_hash VARCHAR(64),
    block_height BIGINT,
    block_time TIMESTAMP WITHOUT TIME ZONE,
    status VARCHAR(32),
    updated_at TIMESTAMP WITHOUT TIME ZONE NOT NULL,
    CONSTRAINT pk_report_attestation_transaction PRIMARY KEY (report_id, signer_aid)
);
