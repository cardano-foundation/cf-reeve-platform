-- LOB-2531: specific credential errors and who rejected a publishing set.
-- A ceremony that failed because the credential was revoked keeps when it was revoked (UTC), so the UI can say
-- "Credential revoked on [date]". A co-signer's reject keeps their Reeve username next to the user id, so the other
-- signers see a name.
ALTER TABLE keri_attestation_ceremony ADD COLUMN IF NOT EXISTS credential_invalid_since TIMESTAMP WITHOUT TIME ZONE;
ALTER TABLE keri_attestation_ceremony_aud ADD COLUMN IF NOT EXISTS credential_invalid_since TIMESTAMP WITHOUT TIME ZONE;

ALTER TABLE keri_publishing_set ADD COLUMN IF NOT EXISTS rejected_by_name VARCHAR(255);
