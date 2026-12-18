package org.cardanofoundation.lob.app.keri_attestation.publishing_set;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import javax.annotation.Nullable;

import lombok.extern.slf4j.Slf4j;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import io.vavr.control.Either;

import org.cardanofoundation.lob.app.blockchain_common.domain.events.AttestedPublishBatch;
import org.cardanofoundation.lob.app.blockchain_common.service_assistance.PublishingSetMerkle;
import org.cardanofoundation.lob.app.keri_attestation.config.KeriAttestationProperties;
import org.cardanofoundation.lob.app.keri_attestation.domain.core.ConsumedAttestation;
import org.cardanofoundation.lob.app.keri_attestation.service.AttestationConsumptionApi;

/**
 * Generic publishing-set orchestration (vLEI epic, LOB-2456-BE-prepare-publication +
 * LOB-2457-BE-attestation-ceremony + LOB-2461 multi-signature): one implementation for every module,
 * which only contributes a {@link PublishingSetModule}.
 *
 * <p><strong>Deviation from decision D1, accepted for reports:</strong> the set is packed and frozen here,
 * synchronously, on the API tier, rather than by the publisher over Kafka. For a report (always K = 1) the
 * outcome is identical. For event sets the packing rule needs the publisher's size knowledge; moving it there only
 * changes who calls {@link PublishingSetModule#freezeBatches}, not the set model, the root, the ceremony
 * or the on-chain format.
 *
 * <p><strong>Multi-signature (LOB-2574):</strong> every required signer anchors the same
 * root in their own wallet, through their own ceremony on {@code PUBLISHING_SET/<setId>}, in any order and
 * in parallel (the creator only opened the session and need not sign).
 * The FIRST recorded signature goes in the batch tx itself; every other signature goes on-chain in its own
 * copy of that tx (same frozen bytes, that signer's 170 ATTEST), so an indexer shows every signer as an
 * attestation of the same record ({@link AttestedPublishBatch#coSignatures()}). Every signature is recorded
 * in {@link PublishingSetSignatureEntity} as the audit trail and
 * stays verifiable in each signer's own KEL. The first signature starts the long pending window, since the
 * other signers may take days.
 */
@Slf4j
@Service
@Transactional
public class PublishingSetService implements PublishingSetApi {

    /**
     * Technical safety limit for one batch's 1447 bytes, leaving room in a 16 KiB Cardano transaction
     * for the inputs, outputs, witnesses and the ~300-500 byte label-170 block. PROVISIONAL: the format
     * spike measures the real 170 size for K. Multi-signature adds nothing on-chain, so it needs no room.
     */
    static final int DEFAULT_MAX_BATCH_METADATA_BYTES = 14_000;

    /** Upper bound for an organisation's signing rule. Also enforced by a CHECK constraint. */
    static final int MAX_REQUIRED_SIGNATURES = 10;

    private final Map<String, PublishingSetModule> modules;
    private final PublishingSetRepository setRepository;
    private final PublishingSetRecordLockRepository lockRepository;
    private final PublishingSetSignatureRepository signatureRepository;
    private final PublishingSetPolicyRepository policyRepository;
    /**
     * Lazy: the ceremony service (which implements this) depends on every AttestationTargetProvider,
     * including {@link PublishingSetAttestationTargetProvider}, which depends on this service.
     */
    private final ObjectProvider<AttestationConsumptionApi> attestationConsumptionApi;
    private final Duration setTtl;
    /** How long a partly signed set waits for its co-signers (replaces the single-signer TTL once the creator signed). */
    private final Duration pendingMaxAge;
    private final ObjectProvider<SignerDetailsResolver> signerDetailsResolver;
    private final Clock clock;
    private final int maxBatchMetadataBytes;
    private final String metadataLabel;

    public PublishingSetService(List<PublishingSetModule> modules,
                                PublishingSetRepository setRepository,
                                PublishingSetRecordLockRepository lockRepository,
                                PublishingSetSignatureRepository signatureRepository,
                                PublishingSetPolicyRepository policyRepository,
                                ObjectProvider<AttestationConsumptionApi> attestationConsumptionApi,
                                ObjectProvider<SignerDetailsResolver> signerDetailsResolver,
                                KeriAttestationProperties properties,
                                // keri_attestation defines no Clock of its own; use the application's if any
                                ObjectProvider<Clock> clock,
                                @Value("${lob.keri-attestation.publishing-set.max-batch-metadata-bytes:" + DEFAULT_MAX_BATCH_METADATA_BYTES + "}") int maxBatchMetadataBytes,
                                // ISO-8601 (e.g. P7D). Read as a string: a bare context has no String-to-Duration converter.
                                @Value("${lob.keri-attestation.publishing-set.pending-max-age:P7D}") String pendingMaxAge,
                                @Value("${lob.l1.transaction.metadata_label:1447}") int metadataLabel) {
        Map<String, PublishingSetModule> byModule = new LinkedHashMap<>();
        modules.forEach(m -> byModule.put(m.module(), m));
        this.modules = Map.copyOf(byModule);
        this.setRepository = setRepository;
        this.lockRepository = lockRepository;
        this.signatureRepository = signatureRepository;
        this.policyRepository = policyRepository;
        this.attestationConsumptionApi = attestationConsumptionApi;
        this.signerDetailsResolver = signerDetailsResolver;
        this.setTtl = properties.freezeMaxAge();
        this.pendingMaxAge = Duration.parse(pendingMaxAge);
        this.clock = clock.getIfAvailable(Clock::systemUTC);
        this.maxBatchMetadataBytes = maxBatchMetadataBytes;
        this.metadataLabel = String.valueOf(metadataLabel);
    }

    @Override
    public Either<ProblemDetail, PreparedPublishingSet> prepare(String organisationId, String module,
                                                                List<String> recordIds, String userId) {
        PublishingSetModule publishingModule = modules.get(module);
        if (publishingModule == null) {
            return Either.left(unknownModule(module));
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
        set.setRequiredSignatures(requiredSignatures(organisationId, module));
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

        log.info("Prepared publishing set {} ({} {} record(s) in {} batch(es), root {}, {} signature(s) required)",
                setId, sortedIds.size(), module, batches.size(), root, set.getRequiredSignatures());

        return Either.right(toView(set));
    }

    @Override
    @Transactional(readOnly = true)
    public Either<ProblemDetail, PreparedPublishingSet> get(String organisationId, String setId) {
        return setRepository.findByIdAndOrganisationId(setId, organisationId)
                .<Either<ProblemDetail, PreparedPublishingSet>>map(set -> Either.right(toView(set)))
                .orElseGet(() -> Either.left(setNotFound(setId)));
    }

    @Override
    public Either<ProblemDetail, PreparedPublishingSet> release(String organisationId, String setId, String userId) {
        Optional<PublishingSetEntity> found = setRepository.findByIdForUpdate(setId)
                .filter(s -> s.getOrganisationId().equals(organisationId));
        if (found.isEmpty()) {
            return Either.left(setNotFound(setId));
        }
        PublishingSetEntity set = found.get();
        if (set.getState() == PublishingSetState.RELEASED) {
            return Either.right(toView(set));
        }
        if (!set.getState().isOpen()) {
            return Either.left(PublishingSetProblems.conflict(PublishingSetProblems.PUBLISHING_SET_INVALID_STATE,
                    "Publishing set %s is %s and can no longer be released.".formatted(setId, set.getState())));
        }
        // Only the creator can cancel their session; an administrator cancel is a follow-up.
        if (!set.getCreatedBy().equals(userId)) {
            return Either.left(preparedByAnotherUser(setId));
        }
        doRelease(set);
        log.info("Publishing set {} cancelled by its creator", setId);

        return Either.right(toView(set));
    }

    /**
     * After the user's wallet timed out on this set: release it right away so they can start again, but only a
     * single-signature set that nobody has signed yet. A multi-signature set keeps its own window: other signers may
     * be signing it, or have signed it already, and their signatures must not be dropped by one user's timeout.
     */
    public Either<ProblemDetail, PreparedPublishingSet> releaseAfterWalletTimeout(String organisationId, String setId,
                                                                                String userId) {
        Optional<PublishingSetEntity> found = setRepository.findByIdForUpdate(setId)
                .filter(s -> s.getOrganisationId().equals(organisationId));
        if (found.isEmpty()) {
            return Either.left(setNotFound(setId));
        }
        PublishingSetEntity set = found.get();
        if (set.getRequiredSignatures() > 1 || set.getState() != PublishingSetState.PREPARED
                || !set.getCreatedBy().equals(userId)) {
            return Either.left(PublishingSetProblems.conflict(PublishingSetProblems.PUBLISHING_SET_INVALID_STATE,
                    "Publishing set %s is kept: it needs %d signatures, is %s, or belongs to another user."
                            .formatted(setId, set.getRequiredSignatures(), set.getState())));
        }
        doRelease(set);

        return Either.right(toView(set));
    }

    @Override
    public Either<ProblemDetail, PreparedPublishingSet> reject(String organisationId, String setId, String userId,
            @Nullable String userName) {
        Optional<PublishingSetEntity> found = setRepository.findByIdForUpdate(setId)
                .filter(s -> s.getOrganisationId().equals(organisationId));
        if (found.isEmpty()) {
            return Either.left(setNotFound(setId));
        }
        PublishingSetEntity set = found.get();
        if (!set.getState().isOpen()) {
            return Either.left(PublishingSetProblems.conflict(PublishingSetProblems.PUBLISHING_SET_INVALID_STATE,
                    "Publishing set %s is %s and can no longer be rejected.".formatted(setId, set.getState())));
        }
        if (set.getCreatedBy().equals(userId)) {
            return Either.left(PublishingSetProblems.unprocessable(PublishingSetProblems.PUBLISHING_SET_INVALID_STATE,
                    "The creator cancels their own publishing set (release) rather than rejecting it."));
        }
        PublishingSetModule publishingModule = modules.get(set.getModule());
        if (publishingModule == null) {
            return Either.left(unknownModule(set.getModule()));
        }
        Optional<ProblemDetail> denied = publishingModule.authorize(set.getOrganisationId(), setRecordIds(set), userId);
        if (denied.isPresent()) {
            return Either.left(denied.get());
        }
        set.setRejectedBy(userId);
        set.setRejectedByName(userName);
        set.setRejectedAt(LocalDateTime.now(clock));
        doRelease(set);
        log.info("Publishing set {} rejected by co-signer {}; records released, {} signature(s) dropped",
                setId, userId, signatureRepository.findBySetIdOrderBySignedAtAsc(setId).size());

        return Either.right(toView(set));
    }

    @Override
    @Transactional(readOnly = true)
    public List<PreparedPublishingSet> pendingSignatures(String organisationId, String module, String userId) {
        PublishingSetModule publishingModule = modules.get(module);
        if (publishingModule == null) {
            return List.of();
        }
        LocalDateTime now = LocalDateTime.now(clock);

        // Every open multi-signature set this user may still sign, signed by others or not yet. Not their
        // own: the creator comes back to it through prepare, which resumes it.
        return java.util.stream.Stream.of(PublishingSetState.PREPARED, PublishingSetState.PENDING_SIGNATURES)
                .flatMap(state -> setRepository.findByOrganisationIdAndModuleAndState(organisationId, module, state).stream())
                .filter(set -> set.getRequiredSignatures() > 1)
                .filter(set -> !set.getCreatedBy().equals(userId))
                .filter(set -> set.getExpiresAt().isAfter(now))
                .filter(set -> signatureRepository.findBySetIdOrderBySignedAtAsc(set.getId()).stream()
                        .noneMatch(s -> s.getUserId().equals(userId)))
                .filter(set -> publishingModule.authorize(organisationId, setRecordIds(set), userId).isEmpty())
                .map(this::toView)
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public Map<String, RecordSigning> latestSigning(String organisationId, String module, Collection<String> recordIds) {
        if (recordIds.isEmpty()) {
            return Map.of();
        }
        Map<String, List<String>> setIdsByRecord = lockRepository.findByModuleAndRecordIdIn(module, recordIds).stream()
                .collect(Collectors.groupingBy(PublishingSetRecordLockEntity::getRecordId,
                        Collectors.mapping(PublishingSetRecordLockEntity::getSetId, Collectors.toList())));
        Map<String, PublishingSetEntity> sets = setRepository.findAllById(setIdsByRecord.values().stream()
                        .flatMap(List::stream).collect(Collectors.toSet())).stream()
                .filter(set -> set.getOrganisationId().equals(organisationId))
                .filter(set -> set.getState() != PublishingSetState.RELEASED)
                .collect(Collectors.toMap(PublishingSetEntity::getId, Function.identity()));
        Map<String, List<PreparedPublishingSet.Signature>> signaturesBySet = signatureRepository
                .findBySetIdInOrderBySignedAtAsc(sets.keySet()).stream()
                .collect(Collectors.groupingBy(PublishingSetSignatureEntity::getSetId, LinkedHashMap::new,
                        Collectors.mapping(sig -> toSignature(sig, sets.get(sig.getSetId())), Collectors.toList())));

        Map<String, RecordSigning> result = new LinkedHashMap<>();
        setIdsByRecord.forEach((recordId, setIds) -> setIds.stream()
                .map(sets::get)
                .filter(Objects::nonNull)
                .max(Comparator.comparing(PublishingSetEntity::getSubmittedAt))
                .ifPresent(set -> result.put(recordId, new RecordSigning(recordId, set.getId(), set.getState(),
                        set.getExpiresAt(), set.getRequiredSignatures(),
                        signaturesBySet.getOrDefault(set.getId(), List.of())))));

        return result;
    }

    @Override
    @Transactional(readOnly = true)
    public boolean isLocked(String module, String recordId) {
        LocalDateTime now = LocalDateTime.now(clock);

        return lockRepository.findByModuleAndRecordIdInAndActiveTrue(module, List.of(recordId)).stream()
                .map(lock -> setRepository.findById(lock.getSetId()))
                .flatMap(Optional::stream)
                .anyMatch(set -> set.getState().isOpen() && set.getExpiresAt().isAfter(now));
    }

    @Override
    public Either<ProblemDetail, List<AttestedPublishBatch>> consumeSigned(String organisationId, String setId,
                                                                           String ceremonyId, String module,
                                                                           List<String> recordIds, String userId) {
        Optional<PublishingSetEntity> found = setRepository.findByIdForUpdate(setId)
                .filter(s -> s.getOrganisationId().equals(organisationId));
        if (found.isEmpty()) {
            return Either.left(setNotFound(setId));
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
            return Either.left(unknownModule(module));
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

        List<PublishingSetSignatureEntity> signatures = recordSignature(set, ceremonyId, userId, attestation);
        LocalDateTime now = LocalDateTime.now(clock);
        if (set.getAttesterAid() == null) {
            // The first signature, whoever gives it, is the on-chain one.
            set.setCeremonyId(ceremonyId);
            set.setAttesterAid(attestation.aid());
            set.setPayloadSaid(attestation.payloadSaid());
            set.setKelSequence(attestation.kelSequence());
        }

        if (signatures.size() < set.getRequiredSignatures()) {
            if (set.getState() == PublishingSetState.PREPARED) {
                // The first signature, whoever gives it, starts the longer window for the other signers.
                set.setState(PublishingSetState.PENDING_SIGNATURES);
                set.setExpiresAt(now.plus(pendingMaxAge));
            }
            setRepository.save(set);
            log.info("Publishing set {} signed by {} ({} of {}); waiting for the other signers", setId, attestation.aid(),
                    signatures.size(), set.getRequiredSignatures());

            return Either.left(pendingProblem(set, signatures.size()));
        }

        set.setState(PublishingSetState.SIGNED);
        set.setSignedAt(now);
        setRepository.save(set);
        // From here the module's own published state (e.g. report.ledgerDispatchApproved) keeps the
        // records immutable; the set lock is no longer needed.
        lockRepository.deactivateBySetId(setId);

        List<String> leaves = set.getBatches().stream().map(PublishingSetBatchEntity::getLeafDigest).toList();
        // Every other signer goes on-chain too, each in its own copy of the batch (same bytes, their 170).
        List<AttestedPublishBatch.CoSignature> coSignatures = signatures.stream()
                .filter(s -> !s.getCeremonyId().equals(set.getCeremonyId()))
                .map(s -> new AttestedPublishBatch.CoSignature(s.getAid(), s.getPayloadSaid(), s.getKelSequence()))
                .toList();
        List<AttestedPublishBatch> result = new ArrayList<>();
        for (PublishingSetBatchEntity batch : set.getBatches()) {
            result.add(new AttestedPublishBatch(setId, batch.getBatchIndex(), set.getBatchCount(), set.getRoot(),
                    PublishingSetMerkle.path(leaves, batch.getBatchIndex()), set.getMetadataLabel(),
                    HexFormat.of().formatHex(batch.getMetadataCbor()), set.getAttesterAid(),
                    set.getPayloadSaid(), set.getKelSequence(), coSignatures));
        }
        log.info("Publishing set {} fully signed ({} of {}, last by {}, on-chain signer {}), {} batch(es) handed to the module",
                setId, signatures.size(), set.getRequiredSignatures(), attestation.aid(), set.getAttesterAid(), result.size());

        return Either.right(result);
    }

    /**
     * Server-side completion (vLEI flow: after the signature the records are "awaiting broadcast", no
     * client involved): consumes the anchored ceremony, records the signature and, once the set has all
     * its signatures, has the owning module publish it. Runs in its own transaction; any failure rolls
     * everything back, leaving the ceremony ATTEST_ANCHORED and the set as it was, so the client's manual
     * publish still works as a fallback.
     *
     * @return the problem that stopped it, or empty when the signature was recorded (and the set
     *         published, if it was the last one needed), or the set was already published
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Optional<ProblemDetail> publishOnAnchor(String ceremonyId, String setId, String userId) {
        // Locked from the first read: consumeSigned locks it again, but Hibernate hands back the instance
        // already in this persistence context without re-reading it, so an unlocked first read would let a
        // cancel or reject committed in between be overwritten by this signature.
        Optional<PublishingSetEntity> found = setRepository.findByIdForUpdate(setId);
        if (found.isEmpty()) {
            return Optional.of(setNotFound(setId));
        }
        PublishingSetEntity set = found.get();
        if (set.getState() == PublishingSetState.SIGNED) {
            return Optional.empty();
        }
        PublishingSetModule publishingModule = modules.get(set.getModule());
        if (publishingModule == null) {
            return Optional.of(unknownModule(set.getModule()));
        }
        List<String> recordIds = setRecordIds(set);

        Either<ProblemDetail, List<AttestedPublishBatch>> signed = consumeSigned(set.getOrganisationId(), setId,
                ceremonyId, set.getModule(), recordIds, userId);
        if (signed.isLeft()) {
            if (PENDING_SIGNATURES.equals(signed.getLeft().getTitle())) {
                return Optional.empty();
            }
            return Optional.of(signed.getLeft());
        }
        // The publisher of record is whoever's signature is on-chain (the first signer).
        String onChainSigner = signatureRepository.findBySetIdOrderBySignedAtAsc(setId).stream()
                .filter(s -> s.getCeremonyId().equals(set.getCeremonyId()))
                .map(PublishingSetSignatureEntity::getUserId)
                .findFirst()
                .orElse(userId);
        Either<ProblemDetail, Void> published = publishingModule.publishSigned(set.getOrganisationId(), recordIds,
                signed.get(), onChainSigner);
        if (published.isLeft()) {
            // Undo the consumption: this transaction must not leave a SIGNED set with unpublished records.
            throw new ServerSidePublishFailed(published.getLeft());
        }
        log.info("Publishing set {} published server-side after the wallet anchored it (ceremony {})", setId, ceremonyId);

        return Optional.empty();
    }

    @Override
    @Transactional(readOnly = true)
    public SigningPolicy signingPolicy(String organisationId, String module) {
        return policyRepository.findById(new PublishingSetPolicyEntity.Key(organisationId, module))
                .map(policy -> new SigningPolicy(organisationId, module, policy.getRequiredSignatures(),
                        policy.getAttestationMode()))
                .orElseGet(() -> new SigningPolicy(organisationId, module, 1, AttestationMode.OPTIONAL));
    }

    /** The organisation's policy for the module; 1 (a single signature) when it has none. */
    private int requiredSignatures(String organisationId, String module) {
        return policyRepository.findById(new PublishingSetPolicyEntity.Key(organisationId, module))
                .map(PublishingSetPolicyEntity::getRequiredSignatures)
                .orElse(1);
    }

    @Override
    public Either<ProblemDetail, SigningPolicy> updateSigningPolicy(String organisationId, String module,
                                                                    int requiredSignatures,
                                                                    @Nullable AttestationMode attestationMode,
                                                                    String userId) {
        if (!modules.containsKey(module)) {
            return Either.left(unknownModule(module));
        }
        if (requiredSignatures < 1 || requiredSignatures > MAX_REQUIRED_SIGNATURES) {
            return Either.left(PublishingSetProblems.unprocessable(PublishingSetProblems.SIGNING_POLICY_INVALID,
                    "Required signatures must be between 1 and %d, got %d."
                            .formatted(MAX_REQUIRED_SIGNATURES, requiredSignatures)));
        }
        PublishingSetPolicyEntity policy = policyRepository.findById(new PublishingSetPolicyEntity.Key(organisationId, module))
                .orElseGet(() -> {
                    PublishingSetPolicyEntity created = new PublishingSetPolicyEntity();
                    created.setOrganisationId(organisationId);
                    created.setModule(module);
                    return created;
                });
        policy.setRequiredSignatures(requiredSignatures);
        if (attestationMode != null) {
            policy.setAttestationMode(attestationMode);
        }
        policy.setUpdatedBy(userId);
        policy.setUpdatedAt(LocalDateTime.now(clock));
        policyRepository.save(policy);
        log.info("Signing policy for {} in organisation {} set to {} signature(s), attestation {} by {}", module,
                organisationId, requiredSignatures, policy.getAttestationMode(), userId);

        return Either.right(new SigningPolicy(organisationId, module, requiredSignatures, policy.getAttestationMode()));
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

    /**
     * Thrown (rolling back the ceremony consumption) when a signature would count the same wallet
     * identifier twice in one set: two Reeve users linked to the same wallet are one signer.
     */
    @org.springframework.web.bind.annotation.ResponseStatus(HttpStatus.CONFLICT)
    public static class DuplicateSignerException extends RuntimeException {
        public DuplicateSignerException(String setId, String aid, Throwable cause) {
            super("Wallet identifier %s has already signed publishing set %s".formatted(aid, setId), cause);
        }
    }

    /** Used by the target provider at ceremony creation and at the ATTEST step. */
    Optional<ProblemDetail> authorizeSigning(String setId, String userId) {
        Optional<PublishingSetEntity> found = setRepository.findById(setId);
        if (found.isEmpty()) {
            return Optional.of(setNotFound(setId));
        }
        PublishingSetEntity set = found.get();
        Optional<ProblemDetail> notSignable = checkSignable(set, userId);
        if (notSignable.isPresent()) {
            return notSignable;
        }
        PublishingSetModule publishingModule = modules.get(set.getModule());
        if (publishingModule == null) {
            return Optional.of(unknownModule(set.getModule()));
        }

        return publishingModule.authorize(set.getOrganisationId(), setRecordIds(set), userId);
    }

    @Transactional(readOnly = true)
    Optional<PublishingSetEntity> find(String setId) {
        return setRepository.findById(setId);
    }

    /**
     * Who may sign now: a single-signature set only its creator; a multi-signature set any user who has not
     * signed it yet, in any order. The module's {@code authorize} decides whether that user may publish at all.
     */
    private Optional<ProblemDetail> checkSignable(PublishingSetEntity set, String userId) {
        if (!set.getState().isOpen()) {
            return Optional.of(PublishingSetProblems.conflict(PublishingSetProblems.PUBLISHING_SET_INVALID_STATE,
                    "Publishing set %s is %s and is not waiting for a signature.".formatted(set.getId(), set.getState())));
        }
        if (!set.getExpiresAt().isAfter(LocalDateTime.now(clock))) {
            return Optional.of(PublishingSetProblems.conflict(PublishingSetProblems.PUBLISHING_SET_EXPIRED,
                    "Publishing set %s expired at %s.".formatted(set.getId(), set.getExpiresAt())));
        }
        if (set.getRequiredSignatures() <= 1 && !set.getCreatedBy().equals(userId)) {
            return Optional.of(preparedByAnotherUser(set.getId()));
        }
        if (signatureRepository.findBySetIdOrderBySignedAtAsc(set.getId()).stream()
                .anyMatch(s -> s.getUserId().equals(userId))) {
            return Optional.of(PublishingSetProblems.conflict(PublishingSetProblems.PUBLISHING_SET_ALREADY_SIGNED,
                    "You have already signed publishing set %s.".formatted(set.getId())));
        }

        return Optional.empty();
    }

    /** Saves the signature and returns all of the set's signatures, this one included. */
    private List<PublishingSetSignatureEntity> recordSignature(PublishingSetEntity set, String ceremonyId,
                                                               String userId, ConsumedAttestation attestation) {
        List<PublishingSetSignatureEntity> existing = signatureRepository.findBySetIdOrderBySignedAtAsc(set.getId());
        if (existing.stream().anyMatch(s -> s.getAid().equals(attestation.aid()))) {
            throw new DuplicateSignerException(set.getId(), attestation.aid(), null);
        }
        PublishingSetSignatureEntity signature = new PublishingSetSignatureEntity();
        signature.setId(UUID.randomUUID().toString());
        signature.setSetId(set.getId());
        signature.setCeremonyId(ceremonyId);
        signature.setUserId(userId);
        signature.setAid(attestation.aid());
        signature.setPayloadSaid(attestation.payloadSaid());
        signature.setKelSequence(attestation.kelSequence());
        signature.setSignedAt(LocalDateTime.now(clock));
        SignerDetailsResolver resolver = signerDetailsResolver.getIfAvailable();
        if (resolver != null) {
            SignerDetailsResolver.SignerDetails details = resolver.resolve(userId, ceremonyId);
            signature.setSignerName(details.name());
            signature.setCredentialType(details.credentialType());
        }
        try {
            // The unique keys (set, user) and (set, aid) are the cross-pod arbiter against counting twice.
            signatureRepository.saveAndFlush(signature);
        } catch (DataIntegrityViolationException e) {
            throw new DuplicateSignerException(set.getId(), attestation.aid(), e);
        }
        List<PublishingSetSignatureEntity> all = new ArrayList<>(existing);
        all.add(signature);

        return all;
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
     * The live open set this user already holds for exactly these records, if its frozen bytes still
     * match the records. A set whose records changed is released here (any signatures it collected no
     * longer count), so the caller prepares a new one.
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
        boolean sameOwnerAndRecords = set.getState().isOpen()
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

    /** Releases expired open sets holding any of these records; reports the first live lock found. */
    private Optional<ProblemDetail> releaseExpiredOrReportLocked(String module, List<String> recordIds) {
        LocalDateTime now = LocalDateTime.now(clock);
        for (PublishingSetRecordLockEntity lock : lockRepository.findByModuleAndRecordIdInAndActiveTrue(module, recordIds)) {
            Optional<PublishingSetEntity> holder = setRepository.findByIdForUpdate(lock.getSetId());
            if (holder.isEmpty()) {
                continue;
            }
            PublishingSetEntity set = holder.get();
            if (set.getState().isOpen() && !set.getExpiresAt().isAfter(now)) {
                log.info("Releasing expired publishing set {}", set.getId());
                doRelease(set);
            } else if (set.getState().isOpen()) {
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

    private static PreparedPublishingSet.Signature toSignature(PublishingSetSignatureEntity s, PublishingSetEntity set) {
        return new PreparedPublishingSet.Signature(s.getUserId(), s.getAid(), s.getPayloadSaid(), s.getKelSequence(),
                s.getSignedAt(), s.getCeremonyId().equals(set.getCeremonyId()), s.getSignerName(), s.getCredentialType());
    }

    private PreparedPublishingSet toView(PublishingSetEntity set) {
        List<PreparedPublishingSet.Signature> signatures = signatureRepository.findBySetIdOrderBySignedAtAsc(set.getId())
                .stream()
                .map(s -> toSignature(s, set))
                .toList();

        return new PreparedPublishingSet(set.getId(), set.getModule(), setRecordIds(set), set.getRecordCount(), set.getBatchCount(),
                set.getRoot(), set.getState(), set.getExpiresAt(), set.getCreatedBy(), set.getRequiredSignatures(),
                signatures, set.getRejectedBy(), set.getRejectedByName());
    }

    private static ProblemDetail pendingProblem(PublishingSetEntity set, int collected) {
        return PublishingSetProblems.of(HttpStatus.ACCEPTED, PENDING_SIGNATURES,
                "Signature recorded: %d of %d. Publishing set %s waits for the remaining signatures."
                        .formatted(collected, set.getRequiredSignatures(), set.getId()));
    }

    private static ProblemDetail forbidden(String detail) {
        return PublishingSetProblems.of(HttpStatus.FORBIDDEN, PublishingSetProblems.PUBLISHING_SET_FORBIDDEN, detail);
    }

    private static ProblemDetail unknownModule(String module) {
        return PublishingSetProblems.unprocessable(PublishingSetProblems.PUBLISHING_SET_MODULE_UNKNOWN,
                "No publishing-set module %s in this deployment.".formatted(module));
    }

    /** Thrown (to roll the transaction back) when the unique lock index rejects a concurrent prepare. */
    @org.springframework.web.bind.annotation.ResponseStatus(HttpStatus.CONFLICT)
    public static class RecordsLockedException extends RuntimeException {
        public RecordsLockedException(String module, List<String> recordIds, Throwable cause) {
            super("%s records %s were locked by a concurrent publishing set".formatted(module, recordIds), cause);
        }
    }

    private static ProblemDetail setNotFound(String setId) {
        return PublishingSetProblems.notFound("No publishing set %s.".formatted(setId));
    }

    private static ProblemDetail preparedByAnotherUser(String setId) {
        return forbidden("Publishing set %s was prepared by another user.".formatted(setId));
    }
}
