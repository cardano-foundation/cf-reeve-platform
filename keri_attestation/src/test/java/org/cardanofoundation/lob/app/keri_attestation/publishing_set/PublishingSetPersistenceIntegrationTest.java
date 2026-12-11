package org.cardanofoundation.lob.app.keri_attestation.publishing_set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import jakarta.persistence.EntityManager;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.ProblemDetail;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.transaction.annotation.Transactional;

import io.vavr.control.Either;

import org.junit.jupiter.api.Test;

import org.cardanofoundation.lob.app.blockchain_common.domain.events.AttestedPublishBatch;
import org.cardanofoundation.lob.app.keri_attestation.config.KeriAttestationProperties;
import org.cardanofoundation.lob.app.keri_attestation.repository.CeremonyRepositoryTest;
import org.cardanofoundation.lob.app.keri_attestation.service.AttestationConsumptionApi;

/**
 * Real Postgres (Testcontainers) + the Flyway migration: the publishing-set tables, the JSONB record-id
 * mapping, the frozen bytes round trip, and the partial unique index that stops two sets from locking the
 * same record across pods.
 */
@SpringBootTest
@ContextConfiguration(classes = CeremonyRepositoryTest.TestConfig.class)
@ActiveProfiles("test")
@Transactional
class PublishingSetPersistenceIntegrationTest {

    @Autowired
    private PublishingSetRepository setRepository;
    @Autowired
    private PublishingSetRecordLockRepository lockRepository;
    @Autowired
    private PublishingSetSignatureRepository signatureRepository;
    @Autowired
    private PublishingSetPolicyRepository policyRepository;
    @Autowired
    private KeriAttestationProperties properties;
    @Autowired
    private EntityManager entityManager;

    private final List<AttestedPublishBatch> publishedBatches = new ArrayList<>();
    private final AtomicReference<Either<ProblemDetail, Void>> publishOutcome = new AtomicReference<>(Either.right(null));

    private final PublishingSetModule fakeModule = new PublishingSetModule() {
        @Override
        public String module() {
            return "REPORT";
        }

        @Override
        public Optional<ProblemDetail> authorize(String organisationId, List<String> recordIds, String userId) {
            return Optional.empty();
        }

        @Override
        public Either<ProblemDetail, Void> publishSigned(String organisationId, List<String> recordIds,
                                                         List<AttestedPublishBatch> batches, String userId) {
            publishedBatches.addAll(batches);
            return publishOutcome.get();
        }

        @Override
        public Either<ProblemDetail, List<FrozenBatch>> freezeBatches(String organisationId, List<String> recordIds,
                                                                      PublishingSetContext context) {
            return Either.right(recordIds.stream().map(id -> new FrozenBatch(List.of(id),
                    (context.setId() + context.submittedAt() + id).getBytes(StandardCharsets.UTF_8))).toList());
        }
    };

    @SuppressWarnings("unchecked")
    private PublishingSetService service() {
        ObjectProvider<AttestationConsumptionApi> consumption = mock(ObjectProvider.class);
        ObjectProvider<Clock> clock = mock(ObjectProvider.class);
        when(clock.getIfAvailable(any())).thenReturn(Clock.systemUTC());
        ObjectProvider<SignerDetailsResolver> signerDetails = mock(ObjectProvider.class);
        return new PublishingSetService(List.of(fakeModule), setRepository, lockRepository, signatureRepository,
                policyRepository, consumption, signerDetails, properties, clock, 14_000, "P7D", 1447);
    }

    @Test
    void preparedSet_roundTripsThroughPostgres_andTheReFreezeStillMatches() {
        PublishingSetService service = service();
        String recordA = UUID.randomUUID().toString();
        String recordB = UUID.randomUUID().toString();

        PreparedPublishingSet prepared = service.prepare("org-1", "REPORT", List.of(recordA, recordB), "user-1").get();
        entityManager.flush();
        entityManager.clear();

        PublishingSetEntity loaded = setRepository.findById(prepared.setId()).orElseThrow();
        assertThat(loaded.getBatches()).hasSize(2);
        assertThat(loaded.getBatches().getFirst().getRecordIds()).hasSize(1);
        assertThat(loaded.getRoot()).isEqualTo(prepared.root());
        // what consumeSigned does: re-freeze from the stored click time and compare with the stored bytes
        byte[] again = fakeModule.freezeBatches("org-1", loaded.getBatches().getFirst().getRecordIds(),
                new PublishingSetContext(loaded.getId(), loaded.getSubmittedAt().toInstant(java.time.ZoneOffset.UTC)))
                .get().getFirst().metadataCbor();
        assertThat(again).isEqualTo(loaded.getBatches().getFirst().getMetadataCbor());
        assertThat(service.isLocked("REPORT", recordA)).isTrue();
    }

    @Test
    void theDatabaseRefusesASecondActiveLockOnTheSameRecord() {
        PublishingSetService service = service();
        String recordId = UUID.randomUUID().toString();
        PreparedPublishingSet prepared = service.prepare("org-1", "REPORT", List.of(recordId), "user-1").get();

        // bypass the service's pre-check, as a concurrent pod racing the same click would
        PublishingSetRecordLockEntity second = new PublishingSetRecordLockEntity();
        second.setId(UUID.randomUUID().toString());
        second.setSetId(prepared.setId());
        second.setModule("REPORT");
        second.setRecordId(recordId);
        second.setActive(true);

        assertThatThrownBy(() -> lockRepository.saveAndFlush(second)).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void aReleasedLockDoesNotBlockTheNextSet() {
        PublishingSetService service = service();
        String recordId = UUID.randomUUID().toString();
        PreparedPublishingSet first = service.prepare("org-1", "REPORT", List.of(recordId), "user-1").get();
        service.release("org-1", first.setId(), "user-1");

        Either<ProblemDetail, PreparedPublishingSet> second = service.prepare("org-1", "REPORT", List.of(recordId), "user-1");

        assertThat(second.isRight()).isTrue();
        entityManager.flush();
    }
}
