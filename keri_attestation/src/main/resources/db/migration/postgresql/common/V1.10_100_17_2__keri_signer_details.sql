-- LOB-2534: who signed, as shown in a report's attestation details.
-- The holder name and credential type are taken from the credential when the wallet is linked, and copied onto
-- each signature when it is recorded, so a later relink never rewrites who signed. The ceremony keeps the Reeve
-- username of whoever started it, as the fallback name.
ALTER TABLE keri_identity_link ADD COLUMN IF NOT EXISTS holder_name VARCHAR(255);
ALTER TABLE keri_identity_link ADD COLUMN IF NOT EXISTS credential_type VARCHAR(255);
ALTER TABLE keri_identity_link_aud ADD COLUMN IF NOT EXISTS holder_name VARCHAR(255);
ALTER TABLE keri_identity_link_aud ADD COLUMN IF NOT EXISTS credential_type VARCHAR(255);

ALTER TABLE keri_attestation_ceremony ADD COLUMN IF NOT EXISTS user_name VARCHAR(255);
ALTER TABLE keri_attestation_ceremony_aud ADD COLUMN IF NOT EXISTS user_name VARCHAR(255);

ALTER TABLE keri_publishing_set_signature ADD COLUMN IF NOT EXISTS signer_name VARCHAR(255);
ALTER TABLE keri_publishing_set_signature ADD COLUMN IF NOT EXISTS credential_type VARCHAR(255);
