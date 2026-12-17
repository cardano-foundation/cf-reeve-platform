# Database split: schemas, migration sets, and data migration runbook

Status: active work (branch `feat/api-publisher-db-split`). Describes how `api` and
`publisher` own separate schemas and flyway migration sets, and how to migrate an
existing environment.

## Target model

| Service | Schema (local compose) | Spring profile | Flyway location sets |
|---|---|---|---|
| api | `reeve_api` | `db-api` | `postgresql/common`, `postgresql/api`, cf seed dirs `common/api`, `prod/common`, `prod/api`, `dev/common`, `dev/api` |
| publisher | `reeve_publisher` | `db-publisher` | `postgresql/common`, `postgresql/publisher`, cf seed dirs `common/publisher`, `prod/common`, `dev/common`, `dev/publisher` |
| merged (monolith dev) | single schema | *(none of the above)* | `dev--yaci-dev-kit` default: `common, api, publisher, prod, dev` + cf dirs (scanned recursively) |

- Schemas come from `DB_SCHEMA` (feeds `DB_URL` `currentSchema`).
- Profiles are pure configuration; they set `spring.flyway.locations` only.
  Compose wires them via `SPRING_PROFILES_ACTIVE` defaults (`dev--yaci-dev-kit,db-api` / `...,db-publisher`).
- Helm does the same via `SPRING_PROFILES_ACTIVE` per deployment (or keeps setting
  `SPRING_FLYWAY_LOCATIONS` as a full replacement — it cannot be appended to, see below).

## Migration folder layout (contract)

Platform module jars (`src/main/resources/db/migration/postgresql/`):

- `common/` — shared DDL: `support` (envers/revinfo), `organisation` *(until SPLIT-1)*
- `api/` — `accounting_reporting_core`, `reporting`, `funding`, `document_vault`, `keri_attestation`
- `publisher/` — `blockchain_publisher`, `netsuite_altavia_erp_adapter`
- `test/` — module test seed data (only referenced from module test configs)

`cf-reeve-db-migrations` repo (checked out under `cf-application/src/main/resources/db/migration/postgresql/cf-reeve-db-migrations`):

- `common/{api,publisher}/` — tenant seeds that must exist in every env
- `prod/{common,api}/`, `dev/{common,api,publisher}/` — per-env seeds
- **Never point a location at a parent folder that contains service subfolders** — flyway scans recursively (e.g. a service listing `cf-reeve-db-migrations/common` would silently apply `common/publisher/...`).

## Facts verified empirically

1. **`spring.flyway.locations` cannot be appended to without code.** Env vars can't
   express `locations[6]` (underscores map to dots); indexed keys from a second
   property source fail binding ("elements left unbound"); YAML lists bind as one
   whole value, first source wins. → Each service/deployment must provide its full
   (short) list; keep it short via the folder contract above.
2. **Flyway validation FAILS if history contains applied rows whose scripts are not
   in the locations** (`Detected applied migration not resolved locally: 1.0.100.6`
   etc.). Verified with a subset-location boot against a fully-migrated schema.
   → Never copy the old `lob_service.flyway_schema_history` into a service schema
   that uses narrower location sets. `ignore-migration-patterns: "*:missing"` exists
   but permanently hides drift — not acceptable as the steady state.
3. Module integration tests intentionally remain "mini-monolith" (they list all
   DDL their classpath offers, e.g. `blockchain_publisher` tests include `api`
   because accounting's `postgresql/test` fixtures in its MAIN jar insert into
   accounting tables). The split topology is only exercised by compose/e2e/helm.

## Data migration runbook (existing env: `lob_service` → `reeve_api` + `reeve_publisher`)

Do **not** dump-restore the schema. Let each service's flyway build its schema from
scratch, then copy data. This keeps per-service histories clean and self-consistent.

1. **Pre-flight** on `lob_service`:
   - list FKs crossing the api/publisher boundary (must be none; if any exist in
     data, they are dropped and become logical links)
   - snapshot per-table row counts and md5 aggregates for verification
2. **Create empty `reeve_api`, `reeve_publisher`; boot api (`db-api`) and publisher
   (`db-publisher`)** so flyway applies each service's own set (histories valid).
3. **Freeze writes** (scale api to 0; publisher consumers drain Kafka).
4. **Wipe seed rows** in both new schemas — the fresh sets include seed migrations
   (`V1.0_200_2` org/currency, report templates) that collide with real data:
   `TRUNCATE <every table except flyway_schema_history> RESTART IDENTITY CASCADE;`
5. **Copy data per service** (table ownership by pattern):
   - publisher: `organisation*`, `revinfo`, `netsuite_adapter_*`, `blockchain_publisher_*`
   - api: everything else in `lob_service`
   - exclude `flyway_schema_history`
   ```bash
   pg_dump --data-only -n lob_service \
     -t 'organisation*' -t 'revinfo' -t 'netsuite_adapter_*' -t 'blockchain_publisher_*' \
     --no-owner --no-privileges | \
   psql -v ON_ERROR_STOP=1 -1 -c 'SET session_replication_role = replica;' -f -
   ```
   `--data-only` emits `setval` for owned/identity sequences (incl. `revinfo_seq`);
   `session_replication_role = replica` avoids FK load-order issues during the
   transaction.
6. **Verify** row counts/md5 against step 1; boot both services (validate green);
   run the postman e2e against the new schemas.
7. **Flip** `DB_SCHEMA` per service (compose env / helm values). Rollback = flip
   back; `lob_service` stays untouched. Drop it after a soak period.

### History row surgery variant (not recommended)

Dumping `lob_service` wholesale twice + dropping foreign tables requires deleting
every history row whose script is not resolvable by the service's location set, or
`ignore-migration-patterns: "*:missing"`. Both leave permanent drift risk.

## Known coupling that the split exposes (tracked separately)

- `netsuite` reconcilation pre-clear writes accounting tables → must fail loudly on
  publisher (table absent) until moved behind an event (SPLIT-2)
- publisher still owns `organisation` tables via `common` (SPLIT-1)
- k8s chart: duplicate `SPRING_FLYWAY_LOCATIONS` emission (last wins), missing
  per-service override, `clean-on-error: true` is a schema-drop hazard during any
  split rollout (SPLIT-9)
