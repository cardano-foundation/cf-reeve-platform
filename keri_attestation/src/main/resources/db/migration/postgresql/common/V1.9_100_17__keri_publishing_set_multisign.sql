-- vLEI attestation epic, multi-signature (LOB-2461, PoC). Every approver signs the same set root in their
-- own wallet; Reeve records each signature here. Only the creator's signature goes on-chain (the 170
-- ATTEST of each batch tx); the others are kept as the audit trail and are verifiable in each signer's KEL.

-- The number of signatures a set needs, copied from the organisation's policy when the set is prepared,
-- so a policy change never moves the goalposts of a set already waiting for signatures.
ALTER TABLE keri_publishing_set ADD COLUMN IF NOT EXISTS required_signatures INT NOT NULL DEFAULT 1;
ALTER TABLE keri_publishing_set ADD COLUMN IF NOT EXISTS rejected_by VARCHAR(255);
ALTER TABLE keri_publishing_set ADD COLUMN IF NOT EXISTS rejected_at TIMESTAMP WITHOUT TIME ZONE;

-- One row per collected signature. The unique keys are the "same person can't count twice" rule: per set,
-- one signature per Reeve user and one per wallet identifier.
CREATE TABLE IF NOT EXISTS keri_publishing_set_signature (
    id VARCHAR(36) PRIMARY KEY,
    set_id VARCHAR(36) NOT NULL REFERENCES keri_publishing_set (id) ON DELETE CASCADE,
    ceremony_id VARCHAR(36) NOT NULL,
    user_id VARCHAR(255) NOT NULL,
    aid VARCHAR(255) NOT NULL,
    payload_said VARCHAR(255) NOT NULL,
    kel_sequence VARCHAR(64) NOT NULL,
    signed_at TIMESTAMP WITHOUT TIME ZONE NOT NULL,
    CONSTRAINT uq_keri_publishing_set_signature_user UNIQUE (set_id, user_id),
    CONSTRAINT uq_keri_publishing_set_signature_aid UNIQUE (set_id, aid),
    CONSTRAINT uq_keri_publishing_set_signature_ceremony UNIQUE (ceremony_id)
);

CREATE INDEX IF NOT EXISTS idx_keri_publishing_set_signature_set ON keri_publishing_set_signature (set_id);

-- Signing rule per organisation and module (LOB-2461-BE-governance-multisig). No row = one signature.
CREATE TABLE IF NOT EXISTS keri_publishing_set_policy (
    organisation_id VARCHAR(255) NOT NULL,
    module VARCHAR(64) NOT NULL,
    required_signatures INT NOT NULL,
    updated_by VARCHAR(255) NOT NULL,
    updated_at TIMESTAMP WITHOUT TIME ZONE NOT NULL,
    PRIMARY KEY (organisation_id, module),
    CONSTRAINT ck_keri_publishing_set_policy_required CHECK (required_signatures BETWEEN 1 AND 10)
);
