-- LOB-2526: where an attested report's transactions landed. Set by the watchdog once a transaction is on-chain;
-- NULL until then (and for rows confirmed before this column existed).
ALTER TABLE blockchain_publisher_report_v2 ADD COLUMN IF NOT EXISTS l1_block_height BIGINT;
ALTER TABLE blockchain_publisher_report_v2 ADD COLUMN IF NOT EXISTS l1_block_time TIMESTAMP WITHOUT TIME ZONE;
ALTER TABLE blockchain_publisher_report_cosignature ADD COLUMN IF NOT EXISTS l1_block_height BIGINT;
ALTER TABLE blockchain_publisher_report_cosignature ADD COLUMN IF NOT EXISTS l1_block_time TIMESTAMP WITHOUT TIME ZONE;
