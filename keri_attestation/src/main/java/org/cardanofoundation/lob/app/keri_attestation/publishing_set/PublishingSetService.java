package org.cardanofoundation.lob.app.keri_attestation.publishing_set;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import lombok.extern.slf4j.Slf4j;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import io.vavr.control.Either;

import org.cardanofoundation.lob.app.blockchain_common.domain.events.AttestedPublishBatch;
import org.cardanofoundation.lob.app.blockchain_common.service_assistance.PublishingSetMerkle;
import org.cardanofoundation.lob.app.keri_attestation.config.KeriAttestationProperties;
import org.cardanofoundation.lob.app.keri_attestation.domain.core.ConsumedAttestation;
import org.cardanofoundation.lob.app.keri_attestation.service.AttestationConsumptionApi;

/**
 * Generic publishing-set orchestration (vLEI epic, LOB-2456-BE-prepare-publication +
 * LOB-2457-BE-attestation-ceremony): one implementation for every module, which only contributes a
 * {@link PublishingSetModule}.
 *
 * <p><strong>Deviation from decision D1, accepted for reports:</strong> the set is packed and frozen here,
 * synchronously, on the API tier, rather than by the publisher over Kafka. For a report (always K = 1) the
 * outcome is identical. For event sets the packing rule needs the publisher's size knowledge; moving it there only
 * changes who calls {@link PublishingSetModule#freezeBatches}, not the set model, the root, the ceremony
 * or the on-chain format.
 */
@Slf4j
@Service
@Transactional
public class PublishingSetService implements PublishingSetApi {

    /**
     * Technical safety limit for one batch's 1447 bytes, leaving room in a 16 KiB Cardano transaction
     * for the inputs, outputs, witnesses and the ~300-500 byte label-170 block. PROVISIONAL: the format
     * spike measures the real 170 size for K and the signer count.
     */
    static final int DEFAULT_MAX_BATCH_METADATA_BYTES = 14_000;

    private final Map<String, PublishingSetModule> modules;
    private final PublishingSetRepository setRepository;
    private final PublishingSetRecordLockRepository lockRepository;
    /**
     * Lazy: the ceremony service (which implements this) depends on every AttestationTargetProvider,
     * including {@link PublishingSetAttestationTargetProvider}, which depends on this service.
     */
    private final ObjectProvider<AttestationConsumptionApi> attestationConsumptionApi;
    private final Duration setTtl;
    private final Clock clock;
    private final int maxBatchMetadataBytes;
    private final String metadataLabel;

    public PublishingSetService(List<PublishingSetModule> modules,
                                PublishingSetRepository setRepository,
                                PublishingSetRecordLockRepository lockRepository,
                                ObjectProvider<AttestationConsumptionApi> attestationConsumptionApi,
                                KeriAttestationProperties properties,
                                // keri_attestation defines no Clock of its own; use the application's if any
                                ObjectProvider<Clock> clock,
                                @Value("${lob.keri-attestation.publishing-set.max-batch-metadata-bytes:" + DEFAULT_MAX_BATCH_METADATA_BYTES + "}") int maxBatchMetadataBytes,
                                @Value("${lob.l1.transaction.metadata_label:1447}") int metadataLabel) {
        Map<String, PublishingSetModule> byModule = new LinkedHashMap<>();
        modules.forEach(m -> byModule.put(m.module(), m));
        this.modules = Map.copyOf(byModule);
        this.setRepository = setRepository;
        this.lockRepository = lockRepository;
        this.attestationConsumptionApi = attestationConsumptionApi;
        this.setTtl = properties.freezeMaxAge();
        this.clock = clock.getIfAvailable(Clock::systemUTC);
        this.maxBatchMetadataBytes = maxBatchMetadataBytes;
        this.metadataLabel = String.valueOf(metadataLabel);
    }

    @Override
    public Either<ProblemDetail, PreparedPublishingSet> prepare(String organisationId, String module,
                                                                List<String> recordIds, String userId) {
        PublishingSetModule publishingModule = modules.get(module);
        if (publishingModule == null) {
            return Either.left(PublishingSetProblems.unprocessable(PublishingSetProblems.PUBLISHING_SET_MODULE_UNKNOWN,
                    "No publishing-set module %s in this deployment.".formatted(module)));
        }
        List<String> sortedIds = recordIds == null ? List.of() : recordIds.stream().distinct().sorted().toList();
        if (sortedIds.isEmpty()) {
            return Either.left(PublishingSetProblems.unprocessable(PublishingSetProblems.NO_RECORDS,
                    "A publishing set needs at least one record."));
        }
        Optional<ProblemDetail> denied = publishingModule.authorize(organisationId, sortedIds, userId);
        if (denied.isPresent()) {
            return Either.left(denied.get());
        }
        // The user is coming back to a set they already prepared (page refresh, closed tab): hand the
        // same set back rather than refusing with RECORDS_LOCKED, as long as it still covers exactly
        // these records and they did not change since. A changed record gets a fresh set below.
        Optional<PublishingSetEntity> resumable = findResumableSet(publishingModule, sortedIds, userId);
        if (resumable.isPresent()) {
            log.info("Resuming publishing set {} for {} records {}", resumable.get().getId(), module, sortedIds);
            return Either.right(toView(resumable.get()));
        }

        Optional<ProblemDetail> locked = releaseExpiredOrReportLocked(module, sortedIds);
        if (locked.isPresent()) {
            return Either.left(locked.get());
        }

        LocalDateTime now = LocalDateTime.now(clock);
        // Truncated: the click time is written into the frozen manifest AND re-read from the database to
        // re-freeze at publish, so it must survive the column's precision unchanged.
        Instant submittedAt = now.toInstant(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS);
        String setId = UUID.randomUUID().toString();

        Either<ProblemDetail, List<FrozenBatch>> frozen = publishingModule.freezeBatches(organisationId, sortedIds,
                new PublishingSetContext(setId, submittedAt));
        if (frozen.isLeft()) {
            return Either.left(frozen.getLeft());
        }
        List<FrozenBatch> batches = frozen.get();
        Optional<ProblemDetail> invalid = validateBatches(sortedIds, batches);
        if (invalid.isPresent()) {
            return Either.left(invalid.get());
        }

        List<String> leaves = batches.stream().map(b -> PublishingSetMerkle.leafDigest(b.metadataCbor())).toList();
        String root = PublishingSetMerkle.root(leaves);

        PublishingSetEntity set = new PublishingSetEntity();
        set.setId(setId);
        set.setOrganisationId(organisationId);
        set.setModule(module);
        set.setState(PublishingSetState.PREPARED);
        set.setRecordCount(sortedIds.size());
        set.setBatchCount(batches.size());
        set.setRoot(root);
        set.setMetadataLabel(metadataLabel);
        set.setCreatedBy(userId);
        set.setSubmittedAt(LocalDateTime.ofInstant(submittedAt, ZoneOffset.UTC));
        set.setExpiresAt(now.plus(setTtl));
        for (int i = 0; i < batches.size(); i++) {
            PublishingSetBatchEntity batch = new PublishingSetBatchEntity();
            batch.setId(UUID.randomUUID().toString());
            batch.setSetId(setId);
            batch.setBatchIndex(i);
            batch.setRecordIds(List.copyOf(batches.get(i).recordIds()));
            batch.setMetadataCbor(batches.get(i).metadataCbor());
            batch.setLeafDigest(leaves.get(i));
            set.getBatches().add(batch);
        }

        try {
            setRepository.saveAndFlush(set);
            for (String recordId : sortedIds) {
                PublishingSetRecordLockEntity lock = new PublishingSetRecordLockEntity();
                lock.setId(UUID.randomUUID().toString());
                lock.setSetId(setId);
                lock.setModule(module);
                lock.setRecordId(recordId);
                lock.setActive(true);
                lockRepository.save(lock);
            }
            lockRepository.flush();
        } catch (DataIntegrityViolationException e) {
            // A concurrent prepare locked one of these records between our check and our insert; the
            // partial unique index is the arbiter. The surrounding transaction rolls back.
            log.info("Lost the record-lock race for module {} records {}", module, sortedIds);
            throw new RecordsLockedException(module, sortedIds, e);
        }

        log.info("Prepared publishing set {} ({} {} record(s) in {} batch(es), root {})",
                setId, sortedIds.size(), module, batches.size(), root);

        return Either.right(toView(set));
    }

    @Override
    @Transactional(readOnly = true)
    public Either<ProblemDetail, PreparedPublishingSet> get(String organisationId, String setId) {
        return setRepository.findByIdAndOrganisationId(setId, organisationId)
                .<Either<ProblemDetail, PreparedPublishingSet>>map(set -> Either.right(toView(set)))
                .orElseGet(() -> Either.left(PublishingSetProblems.notFound("No publishing set %s.".formatted(setId))));
    }

    @Override
    public Either<ProblemDetail, PreparedPublishingSet> release(String organisationId, String setId, String userId) {
        Optional<PublishingSetEntity> found = setRepository.findByIdForUpdate(setId)
                .filter(s -> s.getOrganisationId().equals(organisationId));
        if (found.isEmpty()) {
            return Either.left(PublishingSetProblems.notFound("No publishing set %s.".formatted(setId)));
        }
        PublishingSetEntity set = found.get();
        if (set.getState() == PublishingSetState.RELEASED) {
            return Either.right(toView(set));
        }
        if (set.getState() != PublishingSetState.PREPARED) {
            return Either.left(PublishingSetProblems.conflict(PublishingSetProblems.PUBLISHING_SET_INVALID_STATE,
                    "Publishing set %s is %s and can no longer be released.".formatted(setId, set.getState())));
        }
        if (!set.getCreatedBy().equals(userId)) {
            return Either.left(PublishingSetProblems.of(org.springframework.http.HttpStatus.FORBIDDEN,
                    PublishingSetProblems.PUBLISHING_SET_FORBIDDEN,
                    "Publishing set %s was prepared by another user.".formatted(setId)));
        }
        doRelease(set);

        return Either.right(toView(set));
    }

    @Override
    @Transactional(readOnly = true)
    public boolean isLocked(String module, String recordId) {
        LocalDateTime now = LocalDateTime.now(clock);

        return lockRepository.findByModuleAndRecordIdInAndActiveTrue(module, List.of(recordId)).stream()
                .map(lock -> setRepository.findById(lock.getSetId()))
                .flatMap(Optional::stream)
                .anyMatch(set -> set.getState() == PublishingSetState.PREPARED && set.getExpiresAt().isAfter(now));
    }

    @Override
    public Either<ProblemDetail, List<AttestedPublishBatch>> consumeSigned(String organisationId, String setId,
                                                                           String ceremonyId, String module,
                                                                           List<String> recordIds, String userId) {
        Optional<PublishingSetEntity> found = setRepository.findByIdForUpdate(setId)
                .filter(s -> s.getOrganisationId().equals(organisationId));
        if (found.isEmpty()) {
            return Either.left(PublishingSetProblems.notFound("No publishing set %s.".formatted(setId)));
        }
        PublishingSetEntity set = found.get();
        Optional<ProblemDetail> notSignable = checkSignable(set, userId);
        if (notSignable.isPresent()) {
            return Either.left(notSignable.get());
        }
        List<String> sortedIds = recordIds.stream().distinct().sorted().toList();
        if (!set.getModule().equals(module) || !setRecordIds(set).equals(sortedIds)) {
            return Either.left(PublishingSetProblems.unprocessable(PublishingSetProblems.PUBLISHING_SET_RECORDS_MISMATCH,
                    "Publishing set %s does not cover exactly these %s records.".formatted(setId, module)));
        }
        PublishingSetModule publishingModule = modules.get(module);
        if (publishingModule == null) {
            return Either.left(PublishingSetProblems.unprocessable(PublishingSetProblems.PUBLISHING_SET_MODULE_UNKNOWN,
                    "No publishing-set module %s in this deployment.".formatted(module)));
        }

        // Freshness BEFORE consuming: a set whose records changed must not burn the ceremony.
        Optional<ProblemDetail> drift = verifyUnchanged(publishingModule, set);
        if (drift.isPresent()) {
            return Either.left(drift.get());
        }

        Either<ProblemDetail, ConsumedAttestation> consumed =
                attestationConsumptionApi.getObject().validateAndConsume(ceremonyId, TARGET_TYPE, setId, userId);
        if (consumed.isLeft()) {
            return Either.left(consumed.getLeft());
        }
        ConsumedAttestation attestation = consumed.get();
        // Defensive: the ceremony anchored whatever prepareDigest returned, which is the root. If these
        // ever differ, the on-chain proof would not verify, so refuse instead of publishing.
        if (!set.getRoot().equals(attestation.digestQb64())) {
            throw new IllegalStateException("Ceremony %s anchored %s but publishing set %s has root %s"
                    .formatted(ceremonyId, attestation.digestQb64(), setId, set.getRoot()));
        }

        set.setState(PublishingSetState.SIGNED);
        set.setCeremonyId(ceremonyId);
        set.setAttesterAid(attestation.aid());
        set.setPayloadSaid(attestation.payloadSaid());
        set.setKelSequence(attestation.kelSequence());
        set.setSignedAt(LocalDateTime.now(clock));
        setRepository.save(set);
        // From here the module's own published state (e.g. report.ledgerDispatchApproved) keeps the
        // records immutable; the set lock is no longer needed.
        lockRepository.deactivateBySetId(setId);

        List<String> leaves = set.getBatches().stream().map(PublishingSetBatchEntity::getLeafDigest).toList();
        List<AttestedPublishBatch> result = new ArrayList<>();
        for (PublishingSetBatchEntity batch : set.getBatches()) {
            result.add(new AttestedPublishBatch(setId, batch.getBatchIndex(), set.getBatchCount(), set.getRoot(),
                    PublishingSetMerkle.path(leaves, batch.getBatchIndex()), set.getMetadataLabel(),
                    HexFormat.of().formatHex(batch.getMetadataCbor()), attestation.aid(),
                    attestation.payloadSaid(), attestation.kelSequence()));
        }
        log.info("Publishing set {} signed by {} (ceremony {}), {} batch(es) handed to the module",
                setId, attestation.aid(), ceremonyId, result.size());

        return Either.right(result);
    }

    /**
     * Server-side completion (vLEI flow: after the signature the records are "awaiting broadcast", no
     * client involved): consumes the anchored ceremony and has the owning module publish the set.
     * Runs in its own transaction; any failure rolls everything back, leaving the ceremony
     * ATTEST_ANCHORED and the set PREPARED, so the client's manual publish still works as a fallback.
     *
     * @return the problem that stopped it, or empty when the set is published (or already was)
     */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    public Optional<ProblemDetail> publishOnAnchor(String ceremonyId, String setId, String userId) {
        Optional<PublishingSetEntity> found = setRepository.findById(setId);
        if (found.isEmpty()) {
            return Optional.of(PublishingSetProblems.notFound("No publishing set %s.".formatted(setId)));
        }
        PublishingSetEntity set = found.get();
        if (set.getState() == PublishingSetState.SIGNED) {
            return Optional.empty();
        }
        PublishingSetModule publishingModule = modules.get(set.getModule());
        if (publishingModule == null) {
            return Optional.of(PublishingSetProblems.unprocessable(PublishingSetProblems.PUBLISHING_SET_MODULE_UNKNOWN,
                    "No publishing-set module %s in this deployment.".formatted(set.getModule())));
        }
        List<String> recordIds = setRecordIds(set);

        Either<ProblemDetail, List<AttestedPublishBatch>> signed = consumeSigned(set.getOrganisationId(), setId,
                ceremonyId, set.getModule(), recordIds, userId);
        if (signed.isLeft()) {
            return Optional.of(signed.getLeft());
        }
        Either<ProblemDetail, Void> published = publishingModule.publishSigned(set.getOrganisationId(), recordIds,
                signed.get(), userId);
        if (published.isLeft()) {
            // Undo the consumption: this transaction must not leave a SIGNED set with unpublished records.
            throw new ServerSidePublishFailed(published.getLeft());
        }
        log.info("Publishing set {} published server-side after the wallet anchored it (ceremony {})", setId, ceremonyId);

        return Optional.empty();
    }

    /** Rolls back {@link #publishOnAnchor}'s transaction, carrying the module's problem out. */
    public static class ServerSidePublishFailed extends RuntimeException {
        private final transient ProblemDetail problem;

        ServerSidePublishFailed(ProblemDetail problem) {
            super(problem.getTitle() + ": " + problem.getDetail());
            this.problem = problem;
        }

        public ProblemDetail problem() {
            return problem;
        }
    }

    /** Used by the target provider at ceremony creation and at the ATTEST step. */
    Optional<ProblemDetail> authorizeSigning(String setId, String userId) {
        Optional<PublishingSetEntity> found = setRepository.findById(setId);
        if (found.isEmpty()) {
            return Optional.of(PublishingSetProblems.notFound("No publishing set %s.".formatted(setId)));
        }
        PublishingSetEntity set = found.get();
        Optional<ProblemDetail> notSignable = checkSignable(set, userId);
        if (notSignable.isPresent()) {
            return notSignable;
        }
        PublishingSetModule publishingModule = modules.get(set.getModule());
        if (publishingModule == null) {
            return Optional.of(PublishingSetProblems.unprocessable(PublishingSetProblems.PUBLISHING_SET_MODULE_UNKNOWN,
                    "No publishing-set module %s in this deployment.".formatted(set.getModule())));
        }

        return publishingModule.authorize(set.getOrganisationId(), setRecordIds(set), userId);
    }

    @Transactional(readOnly = true)
    Optional<PublishingSetEntity> find(String setId) {
        return setRepository.findById(setId);
    }

    private Optional<ProblemDetail> checkSignable(PublishingSetEntity set, String userId) {
        if (set.getState() != PublishingSetState.PREPARED) {
            return Optional.of(PublishingSetProblems.conflict(PublishingSetProblems.PUBLISHING_SET_INVALID_STATE,
                    "Publishing set %s is %s, not PREPARED.".formatted(set.getId(), set.getState())));
        }
        if (!set.getExpiresAt().isAfter(LocalDateTime.now(clock))) {
            return Optional.of(PublishingSetProblems.conflict(PublishingSetProblems.PUBLISHING_SET_EXPIRED,
                    "Publishing set %s expired at %s.".formatted(set.getId(), set.getExpiresAt())));
        }
        // Single signer (phase 1): the user who clicked Publish & Attest signs. Co-signers are LOB-2461.
        if (!set.getCreatedBy().equals(userId)) {
            return Optional.of(PublishingSetProblems.of(org.springframework.http.HttpStatus.FORBIDDEN,
                    PublishingSetProblems.PUBLISHING_SET_FORBIDDEN,
                    "Publishing set %s was prepared by another user.".formatted(set.getId())));
        }

        return Optional.empty();
    }

    private Optional<ProblemDetail> verifyUnchanged(PublishingSetModule publishingModule, PublishingSetEntity set) {
        PublishingSetContext context = new PublishingSetContext(set.getId(),
                set.getSubmittedAt().toInstant(ZoneOffset.UTC));
        Either<ProblemDetail, List<FrozenBatch>> again =
                publishingModule.freezeBatches(set.getOrganisationId(), setRecordIds(set), context);
        if (again.isLeft()) {
            return Optional.of(again.getLeft());
        }
        List<FrozenBatch> now = again.get();
        List<PublishingSetBatchEntity> frozen = set.getBatches();
        boolean same = now.size() == frozen.size();
        for (int i = 0; same && i < now.size(); i++) {
            same = Arrays.equals(now.get(i).metadataCbor(), frozen.get(i).getMetadataCbor())
                    && now.get(i).recordIds().equals(frozen.get(i).getRecordIds());
        }
        if (!same) {
            log.warn("Records of publishing set {} changed since it was prepared", set.getId());
            return Optional.of(PublishingSetProblems.unprocessable(PublishingSetProblems.ATTESTED_CONTENT_CHANGED,
                    "The records of publishing set %s changed after it was prepared; prepare and sign again."
                            .formatted(set.getId())));
        }

        return Optional.empty();
    }

    private Optional<ProblemDetail> validateBatches(List<String> sortedIds, List<FrozenBatch> batches) {
        if (batches.isEmpty()) {
            return Optional.of(PublishingSetProblems.unprocessable(PublishingSetProblems.NO_RECORDS,
                    "The module produced no publish batch."));
        }
        List<String> covered = batches.stream().flatMap(b -> b.recordIds().stream()).sorted().toList();
        if (!covered.equals(sortedIds)) {
            throw new IllegalStateException("Publish batches must cover each selected record exactly once");
        }
        for (FrozenBatch batch : batches) {
            if (batch.metadataCbor().length > maxBatchMetadataBytes) {
                return Optional.of(PublishingSetProblems.unprocessable(PublishingSetProblems.TOO_LARGE_TO_ATTEST,
                        "Records %s produce %d bytes of on-chain metadata; at most %d fit in one Cardano transaction with the attestation."
                                .formatted(batch.recordIds(), batch.metadataCbor().length, maxBatchMetadataBytes)));
            }
        }

        return Optional.empty();
    }

    /**
     * The live PREPARED set this user already holds for exactly these records, if its frozen bytes still
     * match the records. A set whose records changed is released here, so the caller prepares a new one.
     */
    private Optional<PublishingSetEntity> findResumableSet(PublishingSetModule publishingModule,
                                                           List<String> sortedIds, String userId) {
        LocalDateTime now = LocalDateTime.now(clock);
        List<String> setIds = lockRepository.findByModuleAndRecordIdInAndActiveTrue(publishingModule.module(), sortedIds)
                .stream().map(PublishingSetRecordLockEntity::getSetId).distinct().toList();
        if (setIds.size() != 1) {
            return Optional.empty();
        }
        Optional<PublishingSetEntity> found = setRepository.findByIdForUpdate(setIds.getFirst());
        if (found.isEmpty()) {
            return Optional.empty();
        }
        PublishingSetEntity set = found.get();
        boolean sameOwnerAndRecords = set.getState() == PublishingSetState.PREPARED
                && set.getExpiresAt().isAfter(now)
                && set.getCreatedBy().equals(userId)
                && setRecordIds(set).equals(sortedIds);
        if (!sameOwnerAndRecords) {
            return Optional.empty();
        }
        if (verifyUnchanged(publishingModule, set).isPresent()) {
            log.info("Records of publishing set {} changed; releasing it so a fresh set is prepared", set.getId());
            doRelease(set);
            return Optional.empty();
        }

        return Optional.of(set);
    }

    /** Releases expired PREPARED sets holding any of these records; reports the first live lock found. */
    private Optional<ProblemDetail> releaseExpiredOrReportLocked(String module, List<String> recordIds) {
        LocalDateTime now = LocalDateTime.now(clock);
        for (PublishingSetRecordLockEntity lock : lockRepository.findByModuleAndRecordIdInAndActiveTrue(module, recordIds)) {
            Optional<PublishingSetEntity> holder = setRepository.findByIdForUpdate(lock.getSetId());
            if (holder.isEmpty()) {
                continue;
            }
            PublishingSetEntity set = holder.get();
            if (set.getState() == PublishingSetState.PREPARED && !set.getExpiresAt().isAfter(now)) {
                log.info("Releasing expired publishing set {}", set.getId());
                doRelease(set);
            } else if (set.getState() == PublishingSetState.PREPARED) {
                return Optional.of(PublishingSetProblems.conflict(PublishingSetProblems.RECORDS_LOCKED,
                        "%s %s is already in publishing set %s awaiting signature.".formatted(module,
                                lock.getRecordId(), set.getId())));
            }
        }

        return Optional.empty();
    }

    private void doRelease(PublishingSetEntity set) {
        set.setState(PublishingSetState.RELEASED);
        set.setReleasedAt(LocalDateTime.now(clock));
        setRepository.save(set);
        lockRepository.deactivateBySetId(set.getId());
    }

    private static List<String> setRecordIds(PublishingSetEntity set) {
        return set.getBatches().stream().flatMap(b -> b.getRecordIds().stream()).sorted().toList();
    }

    private static PreparedPublishingSet toView(PublishingSetEntity set) {
        return new PreparedPublishingSet(set.getId(), set.getModule(), set.getRecordCount(), set.getBatchCount(),
                set.getRoot(), set.getState(), set.getExpiresAt());
    }

    /** Thrown (to roll the transaction back) when the unique lock index rejects a concurrent prepare. */
    @org.springframework.web.bind.annotation.ResponseStatus(org.springframework.http.HttpStatus.CONFLICT)
    public static class RecordsLockedException extends RuntimeException {
        public RecordsLockedException(String module, List<String> recordIds, Throwable cause) {
            super("%s records %s were locked by a concurrent publishing set".formatted(module, recordIds), cause);
        }
    }
}
