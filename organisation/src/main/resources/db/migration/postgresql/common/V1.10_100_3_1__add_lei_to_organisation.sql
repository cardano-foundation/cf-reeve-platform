-- LOB-2506: the organisation's LEI (ISO 17442), needed to attest with vLEI. NULL = not set.
ALTER TABLE organisation ADD COLUMN IF NOT EXISTS lei VARCHAR(20);
ALTER TABLE organisation_aud ADD COLUMN IF NOT EXISTS lei VARCHAR(20);
