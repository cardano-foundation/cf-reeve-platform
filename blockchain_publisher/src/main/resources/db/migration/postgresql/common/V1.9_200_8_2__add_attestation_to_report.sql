-- vLEI attestation epic (LOB-2455): a report published with Publish & Attest carries its signed,
-- frozen publish batch (AttestedPublishBatch as JSON). NULL for plain reports.
ALTER TABLE blockchain_publisher_report_v2 ADD COLUMN IF NOT EXISTS attestation JSONB;
