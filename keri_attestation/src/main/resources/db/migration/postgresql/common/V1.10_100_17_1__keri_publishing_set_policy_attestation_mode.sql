-- LOB-2506: per organisation and module, whether vLEI attestation is OPTIONAL (today's behaviour) or MANDATORY.
-- It lives on the same row as the signature count (LOB-2574). No row = OPTIONAL with one signature.
ALTER TABLE keri_publishing_set_policy ADD COLUMN IF NOT EXISTS attestation_mode VARCHAR(16) NOT NULL DEFAULT 'OPTIONAL';
ALTER TABLE keri_publishing_set_policy DROP CONSTRAINT IF EXISTS ck_keri_publishing_set_policy_mode;
ALTER TABLE keri_publishing_set_policy ADD CONSTRAINT ck_keri_publishing_set_policy_mode
    CHECK (attestation_mode IN ('OPTIONAL', 'MANDATORY'));

-- Switching MANDATORY off switches off a compliance control, so every change is audited (Envers).
CREATE TABLE IF NOT EXISTS keri_publishing_set_policy_aud (
    organisation_id VARCHAR(255) NOT NULL,
    module VARCHAR(64) NOT NULL,
    required_signatures INT,
    attestation_mode VARCHAR(16),
    updated_by VARCHAR(255),
    updated_at TIMESTAMP WITHOUT TIME ZONE,
    rev INTEGER NOT NULL,
    revtype SMALLINT NOT NULL,
    CONSTRAINT pk_keri_publishing_set_policy_aud PRIMARY KEY (organisation_id, module, rev, revtype),
    CONSTRAINT fk_keri_publishing_set_policy_aud_rev FOREIGN KEY (rev) REFERENCES revinfo (rev)
);
