-- Databases that ran a 1.10.0 pre-release build recorded the publishing-set migrations as 1.9.100.16 and
-- 1.9.100.17. They were renumbered (same content, same checksums) so that upgrading from 1.9.0 works with
-- out-of-order off. Rename the recorded rows to match. A no-op everywhere else, including a fresh database.
DO $$
BEGIN
    IF to_regclass('${flyway:defaultSchema}.${flyway:table}') IS NOT NULL THEN
        UPDATE "${flyway:defaultSchema}"."${flyway:table}"
           SET version = '1.10.100.16', script = 'V1.10_100_16__keri_attestation_publishing_set.sql'
         WHERE version = '1.9.100.16' AND script = 'V1.9_100_16__keri_attestation_publishing_set.sql';
        UPDATE "${flyway:defaultSchema}"."${flyway:table}"
           SET version = '1.10.100.16.1', script = 'V1.10_100_16_1__keri_publishing_set_multisign.sql'
         WHERE version = '1.9.100.17' AND script = 'V1.9_100_17__keri_publishing_set_multisign.sql';
    END IF;
END
$$;
