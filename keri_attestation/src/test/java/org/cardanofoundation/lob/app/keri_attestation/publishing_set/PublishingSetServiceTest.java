package org.cardanofoundation.lob.app.keri_attestation.publishing_set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;

import io.vavr.control.Either;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.cardanofoundation.lob.app.blockchain_common.domain.events.AttestedPublishBatch;
import org.cardanofoundation.lob.app.blockchain_common.service_assistance.PublishingSetMerkle;
import org.cardanofoundation.lob.app.keri_attestation.config.KeriAttestationProperties;
import org.cardanofoundation.lob.app.keri_attestation.domain.core.AttestationDigest;
import org.cardanofoundation.lob.app.keri_attestation.domain.core.AttestationTimedOutEvent;
import org.cardanofoundation.lob.app.keri_attestation.domain.core.ConsumedAttestation;
import org.cardanofoundation.lob.app.keri_attestation.service.AttestationConsumptionApi;

class PublishingSetServiceTest {

    private static final String ORG = "org-1";
    private static final String USER = "user-1";
    private static final Instant NOW = Instant.parse("2026-11-25T10:15:30.123Z");

    private final Map<String, PublishingSetEntity> sets = new HashMap<>();
    private final List<PublishingSetRecordLockEntity> locks = new ArrayList<>();
    private final AtomicReference<String> reportContent = new AtomicReference<>("v1");

    private PublishingSetRepository setRepository;
    private PublishingSetRecordLockRepository lockRepository;
    private AttestationConsumptionApi consumptionApi;
    private Clock clock;
    private PublishingSetService service;

    /** A fake module: one record per batch, bytes = set id + click time + current content. */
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
            return Either.right(recordIds.stream()
                    .map(id -> new FrozenBatch(List.of(id), (context.setId() + "|" + context.submittedAt() + "|" + id
                            + "|" + reportContent.get()).getBytes(StandardCharsets.UTF_8)))
                    .toList());
        }
    };

    @BeforeEach
    void setUp() {
        setRepository = mock(PublishingSetRepository.class);
        lockRepository = mock(PublishingSetRecordLockRepository.class);
        consumptionApi = mock(AttestationConsumptionApi.class);
        clock = Clock.fixed(NOW, ZoneOffset.UTC);
        KeriAttestationProperties properties = mock(KeriAttestationProperties.class);
        when(properties.freezeMaxAge()).thenReturn(Duration.ofHours(1));

        lenient().when(setRepository.saveAndFlush(any())).thenAnswer(inv -> {
            PublishingSetEntity set = inv.getArgument(0);
            sets.put(set.getId(), set);
            return set;
        });
        lenient().when(setRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        lenient().when(setRepository.findByIdForUpdate(anyString())).thenAnswer(inv -> Optional.ofNullable(sets.get(inv.<String>getArgument(0))));
        lenient().when(setRepository.findById(anyString())).thenAnswer(inv -> Optional.ofNullable(sets.get(inv.<String>getArgument(0))));
        lenient().when(lockRepository.save(any())).thenAnswer(inv -> {
            locks.add(inv.getArgument(0));
            return inv.getArgument(0);
        });
        lenient().when(lockRepository.findByModuleAndRecordIdInAndActiveTrue(anyString(), anyCollection())).thenAnswer(inv ->
                locks.stream().filter(l -> l.isActive() && l.getModule().equals(inv.getArgument(0))
                        && inv.<java.util.Collection<String>>getArgument(1).contains(l.getRecordId())).toList());
        lenient().when(lockRepository.deactivateBySetId(anyString())).thenAnswer(inv -> {
            locks.stream().filter(l -> l.getSetId().equals(inv.getArgument(0))).forEach(l -> l.setActive(false));
            return 1;
        });

        @SuppressWarnings("unchecked")
        org.springframework.beans.factory.ObjectProvider<AttestationConsumptionApi> consumptionApiProvider =
                mock(org.springframework.beans.factory.ObjectProvider.class);
        lenient().when(consumptionApiProvider.getObject()).thenReturn(consumptionApi);
        service = new PublishingSetService(List.of(fakeModule), setRepository, lockRepository, consumptionApiProvider,
                properties, clockProvider(clock), 14_000, 1447);
    }

    @SuppressWarnings("unchecked")
    private static org.springframework.beans.factory.ObjectProvider<Clock> clockProvider(Clock clock) {
        org.springframework.beans.factory.ObjectProvider<Clock> provider = mock(org.springframework.beans.factory.ObjectProvider.class);
        when(provider.getIfAvailable(any())).thenReturn(clock);
        return provider;
    }

    @Test
    void prepare_freezesOneBatchPerRecord_rootOverLeaves_locksRecords() {
        PreparedPublishingSet prepared = service.prepare(ORG, "REPORT", List.of("r1"), USER).get();

        PublishingSetEntity set = sets.get(prepared.setId());
        assertThat(prepared.batchCount()).isEqualTo(1);
        assertThat(prepared.recordCount()).isEqualTo(1);
        assertThat(prepared.state()).isEqualTo(PublishingSetState.PREPARED);
        // K = 1: the root is the leaf of the only batch
        assertThat(prepared.root()).isEqualTo(PublishingSetMerkle.leafDigest(set.getBatches().getFirst().getMetadataCbor()));
        // click time truncated to the second, so it survives the DB round trip and re-freezing reproduces it
        assertThat(new String(set.getBatches().getFirst().getMetadataCbor(), StandardCharsets.UTF_8))
                .contains("2026-11-25T10:15:30Z");
        assertThat(service.isLocked("REPORT", "r1")).isTrue();
        assertThat(service.isLocked("REPORT", "r2")).isFalse();
    }

    @Test
    void prepare_refusesARecordAnotherUserIsSigning() {
        service.prepare(ORG, "REPORT", List.of("r1"), USER);

        Either<ProblemDetail, PreparedPublishingSet> second = service.prepare(ORG, "REPORT", List.of("r1"), "someone-else");

        assertThat(second.getLeft().getTitle()).isEqualTo(PublishingSetProblems.RECORDS_LOCKED);
        assertThat(second.getLeft().getStatus()).isEqualTo(HttpStatus.CONFLICT.value());
    }

    @Test
    void prepare_sameUserComingBack_getsTheSameSet() {
        PreparedPublishingSet first = service.prepare(ORG, "REPORT", List.of("r1"), USER).get();

        PreparedPublishingSet again = service.prepare(ORG, "REPORT", List.of("r1"), USER).get();

        assertThat(again.setId()).isEqualTo(first.setId());
        assertThat(again.root()).isEqualTo(first.root());
        assertThat(sets).hasSize(1);
    }

    @Test
    void prepare_sameUserComingBack_afterTheRecordChanged_getsAFreshSet() {
        PreparedPublishingSet first = service.prepare(ORG, "REPORT", List.of("r1"), USER).get();
        reportContent.set("v2");

        PreparedPublishingSet again = service.prepare(ORG, "REPORT", List.of("r1"), USER).get();

        assertThat(again.setId()).isNotEqualTo(first.setId());
        assertThat(sets.get(first.setId()).getState()).isEqualTo(PublishingSetState.RELEASED);
        assertThat(service.isLocked("REPORT", "r1")).isTrue();
    }

    @Test
    void prepare_sameUser_butADifferentSelection_isStillRefused() {
        service.prepare(ORG, "REPORT", List.of("r1", "r2"), USER);

        Either<ProblemDetail, PreparedPublishingSet> subset = service.prepare(ORG, "REPORT", List.of("r1"), USER);

        assertThat(subset.getLeft().getTitle()).isEqualTo(PublishingSetProblems.RECORDS_LOCKED);
    }

    @Test
    void prepare_releasesAnExpiredSetHoldingTheRecord() {
        PreparedPublishingSet first = service.prepare(ORG, "REPORT", List.of("r1"), USER).get();
        sets.get(first.setId()).setExpiresAt(sets.get(first.setId()).getExpiresAt().minusHours(2));

        Either<ProblemDetail, PreparedPublishingSet> second = service.prepare(ORG, "REPORT", List.of("r1"), USER);

        assertThat(second.isRight()).isTrue();
        assertThat(sets.get(first.setId()).getState()).isEqualTo(PublishingSetState.RELEASED);
    }

    @Test
    void prepare_refusesABatchTooLargeForOneTransaction() {
        reportContent.set("x".repeat(20_000));

        Either<ProblemDetail, PreparedPublishingSet> result = service.prepare(ORG, "REPORT", List.of("r1"), USER);

        assertThat(result.getLeft().getTitle()).isEqualTo(PublishingSetProblems.TOO_LARGE_TO_ATTEST);
        assertThat(sets).isEmpty();
    }

    @Test
    void prepare_multipleRecords_rootCoversEveryBatchInSortedOrder() {
        PreparedPublishingSet prepared = service.prepare(ORG, "REPORT", List.of("r3", "r1", "r2"), USER).get();

        PublishingSetEntity set = sets.get(prepared.setId());
        assertThat(set.getBatches()).extracting(b -> b.getRecordIds().getFirst()).containsExactly("r1", "r2", "r3");
        assertThat(prepared.root()).isEqualTo(PublishingSetMerkle.root(
                set.getBatches().stream().map(PublishingSetBatchEntity::getLeafDigest).toList()));
    }

    @Test
    void consumeSigned_happyPath_marksSigned_unlocks_andReturnsProvableBatches() {
        PreparedPublishingSet prepared = service.prepare(ORG, "REPORT", List.of("r1", "r2", "r3"), USER).get();
        when(consumptionApi.validateAndConsume("cer-1", PublishingSetApi.TARGET_TYPE, prepared.setId(), USER))
                .thenReturn(Either.right(new ConsumedAttestation("cer-1", "Eaid", prepared.root(), "Esaid", "1447", "7")));

        List<AttestedPublishBatch> batches = service.consumeSigned(ORG, prepared.setId(), "cer-1", "REPORT",
                List.of("r1", "r2", "r3"), USER).get();

        assertThat(batches).hasSize(3);
        for (AttestedPublishBatch batch : batches) {
            String leaf = PublishingSetMerkle.leafDigest(HexFormat.of().parseHex(batch.metadataCborHex()));
            assertThat(PublishingSetMerkle.rootFromPath(leaf, batch.batchIndex(), batch.batchCount(), batch.merklePath()))
                    .isEqualTo(prepared.root());
            assertThat(batch.aid()).isEqualTo("Eaid");
            assertThat(batch.payloadSaid()).isEqualTo("Esaid");
            assertThat(batch.kelSequence()).isEqualTo("7");
            assertThat(batch.metadataTag()).isEqualTo("1447");
        }
        assertThat(sets.get(prepared.setId()).getState()).isEqualTo(PublishingSetState.SIGNED);
        assertThat(service.isLocked("REPORT", "r1")).isFalse();
    }

    @Test
    void consumeSigned_recordsChangedSincePrepare_failsClosedWithoutBurningTheCeremony() {
        PreparedPublishingSet prepared = service.prepare(ORG, "REPORT", List.of("r1"), USER).get();
        reportContent.set("v2");

        Either<ProblemDetail, List<AttestedPublishBatch>> result = service.consumeSigned(ORG, prepared.setId(), "cer-1",
                "REPORT", List.of("r1"), USER);

        assertThat(result.getLeft().getTitle()).isEqualTo(PublishingSetProblems.ATTESTED_CONTENT_CHANGED);
        verify(consumptionApi, never()).validateAndConsume(anyString(), anyString(), anyString(), anyString());
        assertThat(sets.get(prepared.setId()).getState()).isEqualTo(PublishingSetState.PREPARED);
    }

    @Test
    void consumeSigned_otherRecordsThanTheSet_isRefused() {
        PreparedPublishingSet prepared = service.prepare(ORG, "REPORT", List.of("r1"), USER).get();

        Either<ProblemDetail, List<AttestedPublishBatch>> result = service.consumeSigned(ORG, prepared.setId(), "cer-1",
                "REPORT", List.of("r2"), USER);

        assertThat(result.getLeft().getTitle()).isEqualTo(PublishingSetProblems.PUBLISHING_SET_RECORDS_MISMATCH);
        verify(consumptionApi, never()).validateAndConsume(anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void consumeSigned_anotherUser_isRefused() {
        PreparedPublishingSet prepared = service.prepare(ORG, "REPORT", List.of("r1"), USER).get();

        Either<ProblemDetail, List<AttestedPublishBatch>> result = service.consumeSigned(ORG, prepared.setId(), "cer-1",
                "REPORT", List.of("r1"), "someone-else");

        assertThat(result.getLeft().getTitle()).isEqualTo(PublishingSetProblems.PUBLISHING_SET_FORBIDDEN);
    }

    @Test
    void consumeSigned_anotherOrganisation_isNotFound() {
        PreparedPublishingSet prepared = service.prepare(ORG, "REPORT", List.of("r1"), USER).get();

        Either<ProblemDetail, List<AttestedPublishBatch>> result = service.consumeSigned("org-2", prepared.setId(), "cer-1",
                "REPORT", List.of("r1"), USER);

        assertThat(result.getLeft().getTitle()).isEqualTo(PublishingSetProblems.PUBLISHING_SET_NOT_FOUND);
    }

    @Test
    void consumeSigned_ceremonyProblem_isPassedThrough_andSetStaysPrepared() {
        PreparedPublishingSet prepared = service.prepare(ORG, "REPORT", List.of("r1"), USER).get();
        ProblemDetail expired = ProblemDetail.forStatus(HttpStatus.CONFLICT);
        expired.setTitle("CEREMONY_EXPIRED");
        when(consumptionApi.validateAndConsume(eq("cer-1"), anyString(), anyString(), anyString()))
                .thenReturn(Either.left(expired));

        Either<ProblemDetail, List<AttestedPublishBatch>> result = service.consumeSigned(ORG, prepared.setId(), "cer-1",
                "REPORT", List.of("r1"), USER);

        assertThat(result.getLeft().getTitle()).isEqualTo("CEREMONY_EXPIRED");
        assertThat(sets.get(prepared.setId()).getState()).isEqualTo(PublishingSetState.PREPARED);
        assertThat(service.isLocked("REPORT", "r1")).isTrue();
    }

    @Test
    void release_unlocksTheRecords() {
        PreparedPublishingSet prepared = service.prepare(ORG, "REPORT", List.of("r1"), USER).get();

        PreparedPublishingSet released = service.release(ORG, prepared.setId(), USER).get();

        assertThat(released.state()).isEqualTo(PublishingSetState.RELEASED);
        assertThat(service.isLocked("REPORT", "r1")).isFalse();
    }

    @Test
    void walletTimeout_releasesTheSet_soTheUserCanStartAgain() {
        PreparedPublishingSet prepared = service.prepare(ORG, "REPORT", List.of("r1"), USER).get();
        PublishingSetAnchoredListener listener = new PublishingSetAnchoredListener(service);

        listener.onTimedOut(new AttestationTimedOutEvent("cer-1", PublishingSetApi.TARGET_TYPE, prepared.setId(), ORG, USER));

        assertThat(service.find(prepared.setId()).orElseThrow().getState()).isEqualTo(PublishingSetState.RELEASED);
        assertThat(service.isLocked("REPORT", "r1")).isFalse();
    }

    @Test
    void walletTimeout_ofAnotherUser_orAnotherTarget_releasesNothing() {
        PreparedPublishingSet prepared = service.prepare(ORG, "REPORT", List.of("r1"), USER).get();
        PublishingSetAnchoredListener listener = new PublishingSetAnchoredListener(service);

        listener.onTimedOut(new AttestationTimedOutEvent("cer-1", PublishingSetApi.TARGET_TYPE, prepared.setId(), ORG, "someone-else"));
        listener.onTimedOut(new AttestationTimedOutEvent("cer-2", "DOCUMENT", prepared.setId(), ORG, USER));

        assertThat(service.find(prepared.setId()).orElseThrow().getState()).isEqualTo(PublishingSetState.PREPARED);
        assertThat(service.isLocked("REPORT", "r1")).isTrue();
    }

    @Test
    void targetProvider_handsTheRootToTheCeremony() {
        PreparedPublishingSet prepared = service.prepare(ORG, "REPORT", List.of("r1"), USER).get();
        PublishingSetAttestationTargetProvider provider = new PublishingSetAttestationTargetProvider(service);

        assertThat(provider.targetType()).isEqualTo("PUBLISHING_SET");
        assertThat(provider.authorize(prepared.setId(), USER)).isEmpty();
        assertThat(provider.authorize(prepared.setId(), "someone-else")).isPresent();
        assertThat(provider.organisationId(prepared.setId())).contains(ORG);
        AttestationDigest digest = provider.prepareDigest(prepared.setId(), "cer-1").get();
        assertThat(digest.digestQb64()).isEqualTo(prepared.root());
        assertThat(digest.metadataLabel()).isEqualTo("1447");
        // idempotent per (set, ceremony)
        assertThat(provider.prepareDigest(prepared.setId(), "cer-1").get()).isEqualTo(digest);
    }

    @Test
    void publishOnAnchor_consumesTheCeremony_andHasTheModulePublishEveryBatch() {
        PreparedPublishingSet prepared = service.prepare(ORG, "REPORT", List.of("r1"), USER).get();
        when(consumptionApi.validateAndConsume("cer-1", PublishingSetApi.TARGET_TYPE, prepared.setId(), USER))
                .thenReturn(Either.right(new ConsumedAttestation("cer-1", "Eaid", prepared.root(), "Esaid", "1447", "7")));

        assertThat(service.publishOnAnchor("cer-1", prepared.setId(), USER)).isEmpty();

        assertThat(sets.get(prepared.setId()).getState()).isEqualTo(PublishingSetState.SIGNED);
        assertThat(publishedBatches).hasSize(1);
        assertThat(publishedBatches.getFirst().root()).isEqualTo(prepared.root());
    }

    @Test
    void publishOnAnchor_moduleRefuses_throwsSoTheConsumptionRollsBack() {
        PreparedPublishingSet prepared = service.prepare(ORG, "REPORT", List.of("r1"), USER).get();
        when(consumptionApi.validateAndConsume(anyString(), anyString(), anyString(), anyString()))
                .thenReturn(Either.right(new ConsumedAttestation("cer-1", "Eaid", prepared.root(), "Esaid", "1447", "7")));
        ProblemDetail refused = ProblemDetail.forStatus(HttpStatus.BAD_REQUEST);
        refused.setTitle("REPORT_ALREADY_PUBLISHED");
        publishOutcome.set(Either.left(refused));

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.publishOnAnchor("cer-1", prepared.setId(), USER))
                .isInstanceOf(PublishingSetService.ServerSidePublishFailed.class)
                .hasMessageContaining("REPORT_ALREADY_PUBLISHED");
    }

    @Test
    void publishOnAnchor_recordsChanged_doesNotConsumeOrPublish() {
        PreparedPublishingSet prepared = service.prepare(ORG, "REPORT", List.of("r1"), USER).get();
        reportContent.set("v2");

        assertThat(service.publishOnAnchor("cer-1", prepared.setId(), USER)).get()
                .extracting(ProblemDetail::getTitle).isEqualTo(PublishingSetProblems.ATTESTED_CONTENT_CHANGED);
        verify(consumptionApi, never()).validateAndConsume(anyString(), anyString(), anyString(), anyString());
        assertThat(publishedBatches).isEmpty();
    }

    @Test
    void publishOnAnchor_alreadySigned_isANoOp() {
        PreparedPublishingSet prepared = service.prepare(ORG, "REPORT", List.of("r1"), USER).get();
        sets.get(prepared.setId()).setState(PublishingSetState.SIGNED);

        assertThat(service.publishOnAnchor("cer-1", prepared.setId(), USER)).isEmpty();
        assertThat(publishedBatches).isEmpty();
    }

    @Test
    void anchoredListener_ignoresOtherTargetTypes_andNeverThrows() {
        PublishingSetService spyService = org.mockito.Mockito.mock(PublishingSetService.class);
        PublishingSetAnchoredListener listener = new PublishingSetAnchoredListener(spyService);

        listener.onAnchored(new org.cardanofoundation.lob.app.keri_attestation.domain.core.AttestationAnchoredEvent(
                "cer-1", "DOCUMENT", "doc-1", ORG, USER));
        verify(spyService, never()).publishOnAnchor(anyString(), anyString(), anyString());

        when(spyService.publishOnAnchor("cer-2", "set-2", USER)).thenThrow(new IllegalStateException("boom"));
        listener.onAnchored(new org.cardanofoundation.lob.app.keri_attestation.domain.core.AttestationAnchoredEvent(
                "cer-2", "PUBLISHING_SET", "set-2", ORG, USER));
        verify(spyService).publishOnAnchor("cer-2", "set-2", USER);
    }
}
