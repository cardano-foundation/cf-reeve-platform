# Environment variable migration (env-var normalization)

Env var names now follow one rule: the property path, with `.`, `-` and camelCase turned into `_`, in uppercase.
The database vars (`DB_*`) are the one exception and keep their names.

**This is a hard rename. Old names are no longer read.** A deployment that still sets an old name silently falls back to the default value; where a property has no default (follower `LOB_BLOCKFROST_API_KEY` outside the dev-kit profile) it fails at startup with "Could not resolve placeholder". Update your deployment config (Helm values, `.env`, secrets) before rolling out this version.

> **KERI identity:** if `LOB_KERI_ATTESTATION_KERIA_BRAN`, `LOB_KERI_ATTESTATION_IDENTIFIER_NAME`, `LOB_BLOCKCHAIN_PUBLISHER_KERI_IDENTIFIER_BRAN` or `LOB_BLOCKCHAIN_PUBLISHER_KERI_IDENTIFIER_NAME` fall back to a default, the agent gets a new AID and existing Veridian pairings break. These names are **unchanged**; just keep them set.

## Core app (api / publisher)

### KERI

| Old | New |
|---|---|
| `LOB_KERI_ATTESTATION_KERIA_BOOTURL` | `LOB_KERI_ATTESTATION_KERIA_BOOT_URL` |
| `LOB_KERI_ATTESTATION_SCHEMA_BASE_URL` | `LOB_KERI_ATTESTATION_CREDENTIAL_POLICY_SCHEMA_BASE_URL` |
| `LOB_KERI_ATTESTATION_EMPLOYEE_SCHEMA_SAID` | `LOB_KERI_ATTESTATION_CREDENTIAL_SCHEMAS_EMPLOYEE_SAID` |
| `LOB_KERI_ATTESTATION_EMPLOYEE_ISSUER_AID` | `LOB_KERI_ATTESTATION_CREDENTIAL_SCHEMAS_EMPLOYEE_TRUSTED_ISSUERS` |
| `LOB_KERI_ATTESTATION_EMPLOYEE_OOBIS` | `LOB_KERI_ATTESTATION_CREDENTIAL_SCHEMAS_EMPLOYEE_OOBIS` |
| `LOB_KERI_ATTESTATION_VLEI_SCHEMA_SAID` | `LOB_KERI_ATTESTATION_CREDENTIAL_SCHEMAS_VLEI_SAID` |
| `LOB_KERI_ATTESTATION_VLEI_GLEIF_ROOT_AID` | `LOB_KERI_ATTESTATION_CREDENTIAL_SCHEMAS_VLEI_TRUSTED_ROOTS` |
| `LOB_KERI_ATTESTATION_VLEI_OOBIS` | `LOB_KERI_ATTESTATION_CREDENTIAL_SCHEMAS_VLEI_OOBIS` |
| `LOB_BLOCKCHAIN_PUBLISHER_KERI_BOOTURL` | `LOB_BLOCKCHAIN_PUBLISHER_KERI_BOOT_URL` (yml key `booturl` → `boot-url`) |

The indexer (`reeve-indexing-example`) now uses the same suffixes: `KERI_CREDENTIAL_SCHEMAS_{EMPLOYEE,VLEI}_{SAID,TRUSTED_ISSUERS,TRUSTED_ROOTS,OOBIS}`.

### Everything else

| Old | New |
|---|---|
| `WEB_EXPOSURE_INCLUDE` | `MANAGEMENT_ENDPOINTS_WEB_EXPOSURE_INCLUDE` |
| `MANAGEMENT_ENDPOINT_SHOW_DETAILS` | `MANAGEMENT_ENDPOINT_HEALTH_SHOW_DETAILS` (see warning below) |
| `OAUTH2_ISSUER_URI` | `SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_ISSUER_URI` |
| `OAUTH2_JWK_SET_URI` | `SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_JWK_SET_URI` |
| `OAUTH2_JWS_ALGORITHMS` | `SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_JWS_ALGORITHMS` |
| `OAUTH2_AUDIENCE` | `SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_AUDIENCES` |
| `OAUTH2_AUTHORITIES_CLAIM_NAME` | `SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_AUTHORITIES_CLAIM_NAME` |
| `OAUTH2_AUTHORITY_PREFIX` | `SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_AUTHORITY_PREFIX` |
| `OAUTH2_PRINCIPAL_CLAIM_NAME` | `SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_PRINCIPAL_CLAIM_NAME` |
| `OAUTH2_REDIRECT_URL` | `SPRINGDOC_SWAGGER_UI_OAUTH2_REDIRECT_URL` |
| `LOB_INDEXER_BASE_URL` | `LOB_INDEXER_URL` |
| `LOB_INDEXER_ENABLE` (compose typo) | `LOB_INDEXER_ENABLED` |
| `LOB_CONFIG_ENCRYPTION_PUBLIC_KEY` | `LOB_SECURITY_CONFIG_ENCRYPTION_PUBLIC_KEY` |
| `LOB_CONFIG_ENCRYPTION_PRIVATE_KEY` | `LOB_SECURITY_CONFIG_ENCRYPTION_PRIVATE_KEY` |
| `FLYWAY_CLEAN_DISABLED` | `SPRING_FLYWAY_CLEAN_DISABLED` |
| `lob_owner_account_mnemonic` | `LOB_OWNER_ACCOUNT_MNEMONIC` (compose and templates now use the uppercase form; the Java property key stays `lob_owner_account_mnemonic`, so **both** forms still work) |
| `SERVER_FORWARDHEADERSSTRATEGY` | `SERVER_FORWARD_HEADERS_STRATEGY` |
| `SPRING_KAFKA_BOOTSTRAPSERVERS` | `SPRING_KAFKA_BOOTSTRAP_SERVERS` |
| `LOB_BLOCKFROST_PASSWORD` (`cf-application/.env.template`, commented) | `LOB_BLOCKFROST_API_KEY`. Template fix only: the core app never read the old name; `LOB_BLOCKFROST_API_KEY` already reached `lob.blockfrost.api_key` |

Unchanged names, yml key renamed, behaviour unchanged: `LOB_L1_TRANSACTION_METADATA_VALIDATION_ENABLED` (key `…validation.enable` → `…validation.enabled`, together with its `@Value`), `LOB_DISPATCHING_STRATEGY_TYPE` (key moved to `lob.dispatching_strategy.type`, the prefix the dispatchers read; the env var already reached them, only the yml default `DELAYED` was dead and it equals their `matchIfMissing`).

## Ledger follower (`_backend-services/cf-reeve-ledger-follower-app`)

| Old | New |
|---|---|
| `DB_USERNAME` | `DB_USER` |
| `DB_DRIVER` | `DB_DRIVER_CLASS_NAME` |
| `WEB_EXPOSURE_INCLUDE` | `MANAGEMENT_ENDPOINTS_WEB_EXPOSURE_INCLUDE` |
| `MANAGEMENT_ENDPOINT_SHOW_DETAILS` | `MANAGEMENT_ENDPOINT_HEALTH_SHOW_DETAILS` |
| `LOB_METADATA_LABEL` | `LOB_TRANSACTION_METADATA_LABEL`. ⚠ The old name was **never read** (its key `lob.transaction.metadata.label` had no reader; the batch processor reads `lob.transaction.metadata_label`, now the key). Do not copy an old `LOB_METADATA_LABEL` value over unless you intend it: a value other than 1447 makes the follower ignore 1447 batches |
| `LOB_ADDRESS_BALANCE_REFRESH_INTERVAL` | `LOB_METRICS_ADDRESS_BALANCE_REFRESH_INTERVAL` |
| `LOB_BLOCKFROST_PASSWORD` | `LOB_BLOCKFROST_API_KEY` (no default: required outside the dev-kit profile, as before) |
| `CLI_BACKEND` | `CARDANO_CLIENT_LIB_BACKEND_TYPE` |
| `STORE_CARDANO_NODE_HOST` / `CARDANO_NODE_IP` (prod) | `STORE_CARDANO_HOST` |
| `STORE_CARDANO_NODE_PORT` / `CARDANO_NODE_PORT` (prod) | `STORE_CARDANO_PORT` |
| `STORE_CARDANO_NODE_PROTOCOL_MAGIC` / `CARDANO_NODE_PROTOCOL_MAGIC` (prod) | `STORE_CARDANO_PROTOCOL_MAGIC` |
| `STORE_CARDANO_SYNC_START_BLOCK_HASH` / `YACI_STORE_CARDANO_SYNC_START_BLOCK_HASH` (prod) | `STORE_CARDANO_SYNC_START_BLOCKHASH` |
| `YACI_STORE_CARDANO_SYNC_START_SLOT` (prod) | `STORE_CARDANO_SYNC_START_SLOT` |
| `SOTRE_CARDANO_PORT` (compose typo) | `STORE_CARDANO_PORT` |
| `BLOCKFROST_PASSWORD` (`.env.template`) | `LOB_BLOCKFROST_API_KEY` |

**Published follower images:** the follower blocks in `docker-compose-kafka-ssl.yml` and `docker-compose.lightweight.yml` run a pinned published image. They set no renamed variable today; once an image built from this version is published, any `DB_USERNAME`/`CLI_BACKEND`/… you pass to them must use the new names.

## Unchanged

- **Database:** `DB_URL`, `DB_USER`, `DB_PASSWORD`, `DB_SCHEMA`, `DB_NAME`, `DB_DRIVER_CLASS_NAME`, `DB_MIN_IDLE`, `DB_MAX_POOL_SIZE`, `DB_IDLE_TIMEOUT`, `DB_CONNECTION_TIMEOUT`, `DB_DIALECT` are the one exception to the rule. In `docker-compose.yml` and `docker-compose.lightweight.yml` the api and the follower interpolate the same host `DB_URL`, as before. **New in `docker-compose-kafka-ssl.yml`:** after the bug fix below, publisher, api and follower there also share the host `DB_URL`. If you export `DB_URL` for that stack, the follower gets it too and loses its `?currentSchema=lob_follower_service` default.
- **KERI:** `LOB_KERI_ATTESTATION_{ENABLED,KERIA_URL,KERIA_BRAN,IDENTIFIER_NAME}`, `LOB_BLOCKCHAIN_PUBLISHER_KERI_{ENABLED,URL,METADATA_LABEL,IDENTIFIER_BRAN,IDENTIFIER_NAME,IDENTIFIER_ROLE}`.

## Bugs fixed

- Four compose services read `DB_URL` from `${DB_USER:-…}`. They now read `${DB_URL:-…}`: `docker-compose-kafka-ssl.yml` (publisher, api, follower) and the follower's own `docker-compose.yml`. If you exported `DB_USER` for those stacks, it no longer leaks into the JDBC URL; an exported `DB_URL` now reaches them instead (see the shared `DB_URL` note above).
- `SOTRE_CARDANO_PORT` and `${LOB_INDEXER_ENABLE}` typos.

## Removed (unused or dead)

| Item | Why |
|---|---|
| `spring.datasource.jpa.*` incl. `DB_DIALECT`, `JPA_SHOW_SQL` (core app only) | Not a Spring Boot path; never applied |
| `spring.servlet.exposure.include`, `spring.health.enabled` (`HEALTH_ENABLED`), `spring.endpoint.health.show-details` | Misplaced copies of `management.*`; never applied |
| `spring.web.spring.web.resources.add-mappings`, `spring.web.spring.mvc.throw-exception-if-no-handler-found` | Wrong nesting; never applied |
| `spring.artemis.embedded.topics=target` | Malformed key; Artemis is not used |
| `store.sync-start-blockhash`, `store.sync-start-slot` (yaci-dev-kit profile) | Mis-indented; yaci-store only reads `store.cardano.sync-start-*` |
| Follower `jpa.show.sql` (`JPA_SHOW_SQL`), `endpoints.health.enabled` (`HEALTH_ENABLED`), prod `blockfrost.url` (`BLOCKFROST_URL`) | Not read by anything |
| `cf-application/.env.template`: `SPRING_CONFIG_LOCATIONS`, `YACI_STORE_ENABLED`, `KEYCLOAK_ENABLED`, `KC_BASE_URL`, `NETSUITE_ALTAVIA_ADAPTER_CLIENT_*`, `FLYWAY_CLEAN_ON_ERROR` | No reader in code or config |
| `LOB_KERI_ATTESTATION_AUTH_BEGIN_CONFIRMATIONS`, `LOB_KERI_ATTESTATION_AUTH_BEGIN_POLL_INTERVAL`, `LOB_KERI_ATTESTATION_EXECUTOR_{WALLET_POOL_SIZE,CONFIRMATION_POOL_SIZE}` | The properties had no effect and are gone. Setting them is ignored (no startup error) |

## Warnings: new override paths

An OS environment variable outranks every config file, profile files included. Path-derived names therefore now also override profile literals that the old names never touched:

- `MANAGEMENT_ENDPOINT_HEALTH_SHOW_DETAILS` overrides `application-prod.yml`'s `show-details: when-authorized`. **Do not carry a dev value such as `always` into prod.**
- `LOB_BLOCKFROST_API_KEY` and `CARDANO_CLIENT_LIB_BACKEND_TYPE` override the follower's `dev--yaci-dev-kit` profile literals.
- An exported `SPRING_FLYWAY_CLEAN_DISABLED` applies in every profile and to test-resource configs, not only where a placeholder reads it.
