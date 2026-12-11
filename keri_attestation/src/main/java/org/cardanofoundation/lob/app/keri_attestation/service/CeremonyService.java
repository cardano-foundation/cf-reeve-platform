package org.cardanofoundation.lob.app.keri_attestation.service;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

import javax.annotation.Nullable;

import lombok.RequiredArgsConstructor;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import io.vavr.control.Either;

import org.cardanofoundation.lob.app.keri_attestation.config.KeriAttestationProperties;
import org.cardanofoundation.lob.app.keri_attestation.domain.core.AttestationAnchoredEvent;
import org.cardanofoundation.lob.app.keri_attestation.domain.core.CeremonyState;
import org.cardanofoundation.lob.app.keri_attestation.domain.core.ConsumedAttestation;
import org.cardanofoundation.lob.app.keri_attestation.domain.entity.KeriAttestationCeremonyEntity;
import org.cardanofoundation.lob.app.keri_attestation.domain.entity.KeriIdentityLinkEntity;
import org.cardanofoundation.lob.app.keri_attestation.domain.view.CeremonyView;
import org.cardanofoundation.lob.app.keri_attestation.domain.view.RequiredSteps;
import org.cardanofoundation.lob.app.keri_attestation.repository.KeriAttestationCeremonyRepository;
import org.cardanofoundation.lob.app.keri_attestation.repository.KeriIdentityLinkRepository;

/**
 * The ceremony state machine. Every transition takes the row lock via
 * {@link KeriAttestationCeremonyRepository#findByIdForUpdate(String)}, so a retry bumping
 * {@code attemptGeneration} cannot interleave with a late step-completion reading the pre-bump
 * generation: the compare-and-set in {@link #completeStep} and {@link #failStep} is only race-free
 * because the read-modify-write happens under that lock.
 *
 * <p>This class holds the full ceremony API. Other modules see only
 * {@link AttestationConsumptionApi}, which exposes {@link #validateAndConsume} and
 * {@link #findConsumed}.
 */
@Service
@RequiredArgsConstructor
@Transactional
public class CeremonyService implements AttestationConsumptionApi {

    /** No longer counts against a user's active-ceremony limit and can never transition again. */
    private static final Set<CeremonyState> TERMINAL_STATES =
            EnumSet.of(CeremonyState.CONSUMED, CeremonyState.FAILED, CeremonyState.EXPIRED);

    /**
     * The resting states {@link #advanceToLinkDerivedFloor} may move a ceremony out of: exactly the
     * states {@link #fastForwardState} can produce as an initial state. A ceremony actively waiting on
     * a step must never be fast-forwarded out from under its own in-flight worker, and terminal states
     * and {@code ATTEST_ANCHORED} are not link-derived at all.
     */
    private static final Set<CeremonyState> LINK_ADVANCEABLE_STATES =
            EnumSet.of(CeremonyState.CREATED, CeremonyState.OOBI_RESOLVED, CeremonyState.CREDENTIAL_RECEIVED);

    /** The subset of {@link #TERMINAL_STATES} {@link #findTerminalNonConsumedCeremonyIds} reports.
     *  {@code CONSUMED} is terminal too but must never be treated as safe to delete. */
    private static final Set<CeremonyState> TERMINAL_NON_CONSUMED_STATES =
            EnumSet.of(CeremonyState.FAILED, CeremonyState.EXPIRED);

    private final KeriAttestationCeremonyRepository ceremonyRepository;
    private final KeriIdentityLinkRepository identityLinkRepository;
    private final KeriAttestationProperties properties;
    private final AttestationTargetProviderRegistry targetProviderRegistry;
    private final ApplicationEventPublisher eventPublisher;

    /**
     * Creates a ceremony, fast-forwarding its initial state from the caller's identity link so it never
     * re-asks for something the user has already done at the identity level. {@code bindingVersion} is
     * captured from the link so a later relink invalidates this ceremony, which
     * {@link #validateAndConsume} checks.
     *
     * <p>The identity-link read takes {@link KeriIdentityLinkRepository#findByUserIdForUpdate} rather
     * than a plain read. Without the lock, a ceremony could be created in the window between a relink
     * invalidating this user's open ceremonies and that same relink updating the link row, and would
     * survive bound to a {@code bindingVersion} the link no longer carries.
     *
     * <p>Lock-order safety: this method holds only the link lock and never locks a ceremony row — it
     * only inserts a new one — so it cannot participate in the ceremony-before-link ordering
     * {@link #completeStep} documents.
     */
    public Either<ProblemDetail, CeremonyView> create(String userId, String organisationId, String targetType,
            String targetId) {
        return create(userId, null, organisationId, targetType, targetId);
    }

    /**
     * @param userName the Reeve username of the caller, kept as the fallback signer name in attestation details
     *                 (LOB-2534); null when unknown
     */
    public Either<ProblemDetail, CeremonyView> create(String userId, @Nullable String userName, String organisationId,
            String targetType, String targetId) {
        // Unlocked read-then-write: two concurrent creates for the same user can both pass this check
        // before either inserts, so the limit can be exceeded by one. Accepted — a soft per-user cap is
        // not worth a row lock on every create.
        long activeCount = ceremonyRepository.countByUserIdAndStateNotIn(userId, TERMINAL_STATES);
        if (activeCount >= properties.limits().maxActiveCeremoniesPerUser()) {
            return Either.left(KeriAttestationProblems.conflict(KeriAttestationProblems.CEREMONY_LIMIT_REACHED,
                    "User %s already has %d active ceremonies, the maximum allowed.".formatted(userId, activeCount)));
        }

        // A ceremony must never be created for a target the caller cannot publish, or for a target type
        // nothing in the application knows how to attest.
        Optional<AttestationTargetProvider> providerOpt = targetProviderRegistry.forType(targetType);
        if (providerOpt.isEmpty()) {
            return Either.left(KeriAttestationProblems.unprocessable(KeriAttestationProblems.TARGET_MISMATCH,
                    "No provider for target type %s.".formatted(targetType)));
        }
        Optional<ProblemDetail> authFailure = providerOpt.get().authorize(targetId, userId);
        if (authFailure.isPresent()) {
            return Either.left(authFailure.get());
        }

        // Captured now, not at AUTH_BEGIN time: publishing runs in blockchain_publisher, whose
        // dispatcher is organisation-scoped, and by then this module can no longer ask the provider
        // (the ceremony may be resumed from another request). Refuse rather than create a ceremony
        // whose AUTH_BEGIN could never be dispatched.
        Optional<String> targetOrganisationId = providerOpt.get().organisationId(targetId);
        if (targetOrganisationId.isEmpty()) {
            return Either.left(KeriAttestationProblems.unprocessable(KeriAttestationProblems.TARGET_MISMATCH,
                    "Target %s/%s has no resolvable organisation.".formatted(targetType, targetId)));
        }
        // The endpoint checked the caller's access to the organisation in the path, so the target must be in it
        if (!targetOrganisationId.get().equals(organisationId)) {
            return Either.left(KeriAttestationProblems.unprocessable(KeriAttestationProblems.TARGET_MISMATCH,
                    "Target %s/%s is not in organisation %s.".formatted(targetType, targetId, organisationId)));
        }

        // The locked finder, not a plain findById — see this method's javadoc.
        Optional<KeriIdentityLinkEntity> linkOpt = identityLinkRepository.findByUserIdForUpdate(userId);
        int bindingVersion = linkOpt.map(KeriIdentityLinkEntity::getBindingVersion).orElse(0);
        CeremonyState initialState = fastForwardState(linkOpt);

        LocalDateTime now = LocalDateTime.now();
        KeriAttestationCeremonyEntity ceremony = new KeriAttestationCeremonyEntity();
        ceremony.setId(UUID.randomUUID().toString());
        ceremony.setUserId(userId);
        ceremony.setUserName(userName);
        ceremony.setBindingVersion(bindingVersion);
        ceremony.setTargetType(targetType);
        ceremony.setTargetId(targetId);
        ceremony.setOrganisationId(organisationId);
        ceremony.setState(initialState);
        ceremony.setAttemptGeneration(0);
        ceremony.setExpiresAt(now.plus(properties.ceremonyTtl()));
        ceremonyRepository.save(ceremony);

        String authBeginTxHash = linkOpt.map(KeriIdentityLinkEntity::getAuthBeginTxHash).orElse(null);
        return Either.right(toView(ceremony, authBeginTxHash));
    }

    /**
     * The endpoint's read: the ceremony must be in {@code organisationId}, the organisation the caller's access was
     * checked in.
     */
    public Either<ProblemDetail, CeremonyView> get(String ceremonyId, String organisationId, String userId) {
        return get(ceremonyRepository.findByIdAndOrganisationIdForUpdate(ceremonyId, organisationId), ceremonyId, userId);
    }

    /**
     * Re-read of a ceremony a step already loaded through {@link #beginStep}, so its organisation was checked there.
     */
    public Either<ProblemDetail, CeremonyView> get(String ceremonyId, String userId) {
        return get(ceremonyRepository.findByIdForUpdate(ceremonyId), ceremonyId, userId);
    }

    private Either<ProblemDetail, CeremonyView> get(Optional<KeriAttestationCeremonyEntity> found, String ceremonyId,
            String userId) {
        if (found.isEmpty()) {
            return Either.left(notFoundProblem(ceremonyId));
        }
        KeriAttestationCeremonyEntity ceremony = found.get();
        if (!ceremony.getUserId().equals(userId)) {
            return Either.left(forbiddenProblem(ceremonyId));
        }

        // A resting ceremony must reflect identity-level progress made after it was created.
        advanceToLinkDerivedFloor(ceremony);

        // Lazy expiry: a read persists and reports EXPIRED rather than erroring — the caller asked for
        // the ceremony's state, and EXPIRED is a perfectly good answer.
        lazilyExpireIfNeeded(ceremony);

        String authBeginTxHash = identityLinkRepository.findById(userId)
                .map(KeriIdentityLinkEntity::getAuthBeginTxHash)
                .orElse(null);
        return Either.right(toView(ceremony, authBeginTxHash));
    }

    /**
     * Begins (or retries) a step. Non-retry requires the ceremony to be exactly in
     * {@code expectedState} and moves it to {@code waitingState}. Retry requires the ceremony to
     * already be in {@code waitingState} (you can only retry the step you are currently waiting on),
     * enforces {@code stepCooldown} against {@code updatedAt}, and bumps {@code attemptGeneration} so
     * that a late completion/failure from the superseded attempt is discarded by {@link #completeStep}
     * / {@link #failStep}'s generation check.
     */
    public Either<ProblemDetail, KeriAttestationCeremonyEntity> beginStep(String ceremonyId, String organisationId,
            String userId, CeremonyState expectedState, CeremonyState waitingState, boolean retry) {
        // Limited to the organisation the endpoint checked the caller's access in: another organisation's ceremony
        // is not found, before anything on it changes
        Optional<KeriAttestationCeremonyEntity> found =
                ceremonyRepository.findByIdAndOrganisationIdForUpdate(ceremonyId, organisationId);
        if (found.isEmpty()) {
            return Either.left(notFoundProblem(ceremonyId));
        }
        KeriAttestationCeremonyEntity ceremony = found.get();
        if (!ceremony.getUserId().equals(userId)) {
            return Either.left(forbiddenProblem(ceremonyId));
        }
        if (lazilyExpireIfNeeded(ceremony)) {
            return Either.left(expiredProblem(ceremonyId));
        }

        // Under the row lock and before the expected-state check below, so a ceremony created before an
        // identity-level step finished is not stuck at its stale initial state. This is what lets
        // credential/request succeed right after oobi/resolve without the caller re-polling GET.
        advanceToLinkDerivedFloor(ceremony);

        LocalDateTime now = LocalDateTime.now();
        if (retry) {
            if (ceremony.getState() != waitingState) {
                return Either.left(invalidStateProblem(ceremonyId, waitingState, ceremony.getState()));
            }
            LocalDateTime cooldownEnds = ceremony.getUpdatedAt().plus(properties.limits().stepCooldown());
            if (now.isBefore(cooldownEnds)) {
                return Either.left(KeriAttestationProblems.conflict(KeriAttestationProblems.STEP_COOLDOWN,
                        "Ceremony %s may not retry before %s.".formatted(ceremonyId, cooldownEnds)));
            }
            ceremony.setAttemptGeneration(ceremony.getAttemptGeneration() + 1);
        } else {
            if (ceremony.getState() != expectedState) {
                return Either.left(invalidStateProblem(ceremonyId, expectedState, ceremony.getState()));
            }
            ceremony.setState(waitingState);
        }
        ceremony.setUpdatedAt(now);
        ceremonyRepository.save(ceremony);
        return Either.right(ceremony);
    }

    /**
     * CAS step completion: applies {@code mutator} and moves {@code from -> to} only if the ceremony
     * is still at generation {@code expectedGeneration} and state {@code from}. A superseded worker
     * (its step was retried, or the ceremony moved on for some other reason) silently no-ops instead
     * of corrupting newer state — there is no way to report failure back to it, by design.
     *
     * <p><b>Global lock order: ceremony before link.</b> This method row-locks the ceremony first, and
     * {@code mutator} commonly locks the identity-link row as well. Every path in this module needing
     * both locks — chiefly {@code KeriOobiService}'s relink — must acquire them in this same order, or
     * two transactions taking them in opposite orders will deadlock.
     *
     * @return {@code true} if the CAS matched and the transition (and mutator) actually ran,
     *         {@code false} if this call was a stale no-op. Callers that do something <em>after</em>
     *         a successful completion which must never happen for a discarded, superseded attempt —
     *         e.g. {@link KeriNotificationCorrelator#markAndDelete} — must gate that on this return
     *         value: claiming/deleting a wallet notification on behalf of a call that the CAS just
     *         discarded could delete a signal a concurrent (winning) attempt still needs.
     */
    public boolean completeStep(String ceremonyId, int expectedGeneration, CeremonyState from, CeremonyState to,
            Consumer<KeriAttestationCeremonyEntity> mutator) {
        Optional<KeriAttestationCeremonyEntity> found = ceremonyRepository.findByIdForUpdate(ceremonyId);
        if (found.isEmpty()) {
            return false;
        }
        KeriAttestationCeremonyEntity ceremony = found.get();
        if (ceremony.getAttemptGeneration() != expectedGeneration || ceremony.getState() != from) {
            return false;
        }
        mutator.accept(ceremony);
        ceremony.setState(to);
        ceremony.setUpdatedAt(LocalDateTime.now());
        ceremonyRepository.save(ceremony);
        if (to == CeremonyState.ATTEST_ANCHORED) {
            // Delivered to @TransactionalEventListener(AFTER_COMMIT) listeners once this transition commits.
            eventPublisher.publishEvent(new AttestationAnchoredEvent(ceremony.getId(), ceremony.getTargetType(),
                    ceremony.getTargetId(), ceremony.getOrganisationId(), ceremony.getUserId()));
        }
        return true;
    }

    /**
     * Guarded update of step-data fields on a ceremony still waiting on the same step: row-locks it,
     * verifies generation and state, applies {@code mutator} and persists. A mismatch — a concurrent
     * retry bumped the generation, or a completion or sweep moved the ceremony on — leaves the row
     * untouched. The same compare-and-set discipline as {@link #completeStep} and {@link #failStep},
     * without a state transition of its own.
     *
     * <p>Every intermediate step-data write goes through this rather than saving the detached entity
     * {@link #beginStep} returned, which happens after that call's row lock is released and could
     * silently overwrite a concurrent transition.
     *
     * <p>{@code mutator} must touch step-data fields only, never {@code state} or
     * {@code attemptGeneration}. A caller that cannot proceed on {@code false} should treat itself as a
     * stale worker: abandon silently in async paths, or return {@code CEREMONY_INVALID_STATE} in
     * synchronous ones.
     *
     * @return {@code true} if the guard matched and the mutator was persisted, {@code false} if this
     *         call was a stale no-op.
     */
    public boolean updateWaitingStepData(String ceremonyId, int expectedGeneration, CeremonyState expectedWaitingState,
            Consumer<KeriAttestationCeremonyEntity> mutator) {
        Optional<KeriAttestationCeremonyEntity> found = ceremonyRepository.findByIdForUpdate(ceremonyId);
        if (found.isEmpty()) {
            return false;
        }
        KeriAttestationCeremonyEntity ceremony = found.get();
        if (ceremony.getAttemptGeneration() != expectedGeneration || ceremony.getState() != expectedWaitingState) {
            return false;
        }
        mutator.accept(ceremony);
        ceremony.setUpdatedAt(LocalDateTime.now());
        ceremonyRepository.save(ceremony);
        return true;
    }

    /**
     * CAS step failure: same generation-and-state guard as {@link #completeStep} — the ceremony must
     * still be at generation {@code expectedGeneration} <em>and</em> in {@code expectedWaitingState}, or
     * this silently no-ops. A generation-only check is not safe here: {@code attemptGeneration} only
     * bumps on retry, so a late failure signal for a step that already completed (generation unchanged)
     * would otherwise pass the CAS and clobber whatever later step the ceremony has since moved on to.
     */
    public void failStep(String ceremonyId, int expectedGeneration, CeremonyState expectedWaitingState,
            String errorTitle, String errorDetail) {
        failStep(ceremonyId, expectedGeneration, expectedWaitingState, errorTitle, errorDetail, null);
    }

    /** {@link #failStep(String, int, CeremonyState, String, String)} for a credential failure that knows when
     *  the credential stopped being valid (LOB-2531). */
    public void failStep(String ceremonyId, int expectedGeneration, CeremonyState expectedWaitingState,
            String errorTitle, String errorDetail, @Nullable LocalDateTime credentialInvalidSince) {
        Optional<KeriAttestationCeremonyEntity> found = ceremonyRepository.findByIdForUpdate(ceremonyId);
        if (found.isEmpty()) {
            return;
        }
        KeriAttestationCeremonyEntity ceremony = found.get();
        if (ceremony.getAttemptGeneration() != expectedGeneration || ceremony.getState() != expectedWaitingState) {
            return;
        }
        ceremony.setErrorTitle(errorTitle);
        ceremony.setErrorDetail(errorDetail);
        ceremony.setCredentialInvalidSince(credentialInvalidSince);
        ceremony.setState(CeremonyState.FAILED);
        ceremony.setUpdatedAt(LocalDateTime.now());
        ceremonyRepository.save(ceremony);
    }

    /**
     * The entry point other modules use. Guards run in order: existence, ownership, target match,
     * ceremony state, expiry, attester AID presence, then the binding-version check that catches a
     * relink since this ceremony was created.
     */
    @Override
    public Either<ProblemDetail, ConsumedAttestation> validateAndConsume(String ceremonyId, String targetType,
            String targetId, String userId) {
        Optional<KeriAttestationCeremonyEntity> found = ceremonyRepository.findByIdForUpdate(ceremonyId);
        if (found.isEmpty()) {
            return Either.left(notFoundProblem(ceremonyId));
        }
        KeriAttestationCeremonyEntity ceremony = found.get();
        if (!ceremony.getUserId().equals(userId)) {
            return Either.left(forbiddenProblem(ceremonyId));
        }
        if (!ceremony.getTargetType().equals(targetType) || !ceremony.getTargetId().equals(targetId)) {
            return Either.left(KeriAttestationProblems.unprocessable(KeriAttestationProblems.TARGET_MISMATCH,
                    "Ceremony %s was created for %s/%s, not %s/%s.".formatted(ceremonyId,
                            ceremony.getTargetType(), ceremony.getTargetId(), targetType, targetId)));
        }
        if (ceremony.getState() != CeremonyState.ATTEST_ANCHORED) {
            return Either.left(invalidStateProblem(ceremonyId, CeremonyState.ATTEST_ANCHORED, ceremony.getState()));
        }
        if (lazilyExpireIfNeeded(ceremony)) {
            return Either.left(expiredProblem(ceremonyId));
        }

        // attesterAid is written the moment a ceremony reaches ATTEST_ANCHORED, so a null here means
        // corruption, not a case to recover from. Failing closed is deliberate: falling back to the
        // current identity link would let a consume racing a relink emit the new AID alongside a digest
        // anchored under the old one.
        if (ceremony.getAttesterAid() == null) {
            return Either.left(KeriAttestationProblems.conflict(KeriAttestationProblems.CEREMONY_INVALID_STATE,
                    "Ceremony %s has no recorded attester AID.".formatted(ceremonyId)));
        }

        // Reaching ATTEST_ANCHORED requires an identity link to have existed at every prior step, so an
        // empty link here is not a normal "never linked" case — it means the link row itself is gone
        // (or the identity has otherwise dropped its binding entirely) since this ceremony was created,
        // which is the same "you're no longer the identity this ceremony was created for" problem as an
        // outright relink, just without a binding_version left to compare against.
        //
        // A plain unlocked read: this method never writes the identity link, only reads its
        // bindingVersion to decide the ceremony's own transition, and the ceremony row is already
        // locked above. The link lock exists to serialize its writers, which this is not.
        Optional<KeriIdentityLinkEntity> linkOpt = identityLinkRepository.findById(userId);
        if (linkOpt.isEmpty() || linkOpt.get().getBindingVersion() != ceremony.getBindingVersion()) {
            return Either.left(KeriAttestationProblems.conflict(KeriAttestationProblems.IDENTITY_RELINKED,
                    "The identity behind ceremony %s has been relinked since it was created.".formatted(ceremonyId)));
        }

        ceremony.setState(CeremonyState.CONSUMED);
        ceremony.setUpdatedAt(LocalDateTime.now());
        ceremonyRepository.save(ceremony);

        return Either.right(new ConsumedAttestation(ceremony.getId(), ceremony.getAttesterAid(),
                ceremony.getMetadataDigest(), ceremony.getPayloadSaid(), ceremony.getMetadataLabel(),
                ceremony.getKelSequence()));
    }

    @Override
    public List<String> findTerminalNonConsumedCeremonyIds(Collection<String> ceremonyIds) {
        if (ceremonyIds.isEmpty()) {
            return List.of();
        }
        return ceremonyRepository.findIdsByIdInAndStateIn(ceremonyIds, TERMINAL_NON_CONSUMED_STATES);
    }

    /**
     * Re-derives the {@link ConsumedAttestation} an already-committed {@link #validateAndConsume}
     * produced. An unlocked {@code findById} is enough: nothing here writes.
     *
     * <p>The returned {@code aid} comes from the ceremony's own persisted attester AID, never from the
     * current identity link, so a relink after the consume cannot make a later reader see the new AID
     * alongside a digest anchored under the old one. A {@code CONSUMED} row without one is treated as
     * corruption rather than falling back to the link.
     */
    @Override
    public Optional<ConsumedAttestation> findConsumed(String ceremonyId) {
        return ceremonyRepository.findById(ceremonyId)
                .filter(ceremony -> ceremony.getState() == CeremonyState.CONSUMED)
                .filter(ceremony -> ceremony.getAttesterAid() != null)
                .map(ceremony -> new ConsumedAttestation(ceremony.getId(), ceremony.getAttesterAid(),
                        ceremony.getMetadataDigest(), ceremony.getPayloadSaid(), ceremony.getMetadataLabel(),
                        ceremony.getKelSequence()));
    }

    // --- internals ---

    /**
     * Recomputes the fast-forward floor from the owner's current identity link and advances the
     * ceremony in place if it is behind. Only moves a ceremony resting in one of
     * {@link #LINK_ADVANCEABLE_STATES}, and never touches {@code attemptGeneration} — this catches a
     * resting state up to the link, it is not a step transition. Guarded on {@code bindingVersion}
     * matching the link, so a relinked ceremony is never advanced using the new identity's progress.
     *
     * <p>Initial-link adoption is the one exception to that guard. {@code create} records
     * {@code bindingVersion == 0} when no link existed yet, and a persisted link's version starts at 1,
     * so a ceremony still at {@code CREATED} with version 0 has never been matched against any link and
     * would otherwise be stuck there forever. That combination adopts the link's current version while
     * advancing; every other mismatch is a genuine relink and still rejects.
     *
     * <p>The link read is an unlocked {@code findById} for the same reason as
     * {@link #validateAndConsume}: it only derives a floor for the already-locked ceremony row.
     */
    private void advanceToLinkDerivedFloor(KeriAttestationCeremonyEntity ceremony) {
        if (!LINK_ADVANCEABLE_STATES.contains(ceremony.getState())) {
            return;
        }
        Optional<KeriIdentityLinkEntity> linkOpt = identityLinkRepository.findById(ceremony.getUserId());
        if (linkOpt.isEmpty()) {
            return;
        }
        KeriIdentityLinkEntity link = linkOpt.get();

        boolean initialLinkAdoption = ceremony.getState() == CeremonyState.CREATED && ceremony.getBindingVersion() == 0;
        if (!initialLinkAdoption && link.getBindingVersion() != ceremony.getBindingVersion()) {
            return;
        }

        CeremonyState floor = fastForwardState(linkOpt);
        boolean adoptsBindingVersion = initialLinkAdoption && link.getBindingVersion() != ceremony.getBindingVersion();
        if (floor.ordinal() > ceremony.getState().ordinal() || adoptsBindingVersion) {
            if (adoptsBindingVersion) {
                ceremony.setBindingVersion(link.getBindingVersion());
            }
            ceremony.setState(floor);
            ceremony.setUpdatedAt(LocalDateTime.now());
            ceremonyRepository.save(ceremony);
        }
    }

    private static CeremonyState fastForwardState(Optional<KeriIdentityLinkEntity> linkOpt) {
        if (linkOpt.isEmpty()) {
            return CeremonyState.CREATED;
        }
        KeriIdentityLinkEntity link = linkOpt.get();
        if (link.getAid() == null) {
            return CeremonyState.CREATED;
        }
        if (link.getCredentialSaid() == null) {
            return CeremonyState.OOBI_RESOLVED;
        }
        // A user-asserted "already published" AUTH_BEGIN has no tx hash but still counts as complete.
        if (link.getAuthBeginTxHash() == null && !link.isAuthBeginAsserted()) {
            return CeremonyState.CREDENTIAL_RECEIVED;
        }
        return CeremonyState.AUTH_BEGIN_CONFIRMED;
    }

    /**
     * A step is required exactly while the ceremony's state precedes the state that step's
     * completion produces — the same rule {@link #fastForwardState} uses to pick a ceremony's initial
     * state, generalized to any state so it also drives {@link #get}'s view of an in-flight ceremony.
     */
    private static RequiredSteps requiredStepsFor(CeremonyState state) {
        boolean oobi = state.ordinal() < CeremonyState.OOBI_RESOLVED.ordinal();
        boolean credential = state.ordinal() < CeremonyState.CREDENTIAL_RECEIVED.ordinal();
        boolean authBegin = state.ordinal() < CeremonyState.AUTH_BEGIN_CONFIRMED.ordinal();
        return new RequiredSteps(oobi, credential, authBegin);
    }

    private static CeremonyView toView(KeriAttestationCeremonyEntity ceremony, String authBeginTxHash) {
        return new CeremonyView(ceremony.getId(), ceremony.getState(), requiredStepsFor(ceremony.getState()),
                ceremony.getErrorTitle(), ceremony.getErrorDetail(), ceremony.getCredentialInvalidSince(),
                ceremony.getMetadataDigest(),
                ceremony.getKelSequence(), ceremony.getKelEventSaid(), authBeginTxHash);
    }

    /** Returns {@code true} if the ceremony is now, or already was, EXPIRED. Expiry is lazy: the
     *  transition is persisted the first time the ceremony is observed past due. */
    private boolean lazilyExpireIfNeeded(KeriAttestationCeremonyEntity ceremony) {
        if (TERMINAL_STATES.contains(ceremony.getState())) {
            return ceremony.getState() == CeremonyState.EXPIRED;
        }
        if (!ceremony.getExpiresAt().isAfter(LocalDateTime.now())) {
            ceremony.setState(CeremonyState.EXPIRED);
            ceremony.setUpdatedAt(LocalDateTime.now());
            ceremonyRepository.save(ceremony);
            return true;
        }
        return false;
    }

    private static ProblemDetail notFoundProblem(String ceremonyId) {
        return KeriAttestationProblems.notFound(KeriAttestationProblems.CEREMONY_NOT_FOUND,
                "Ceremony %s was not found.".formatted(ceremonyId));
    }

    private static ProblemDetail forbiddenProblem(String ceremonyId) {
        return KeriAttestationProblems.forbidden(
                "Ceremony %s does not belong to the current user.".formatted(ceremonyId));
    }

    private static ProblemDetail invalidStateProblem(String ceremonyId, CeremonyState expected, CeremonyState actual) {
        return KeriAttestationProblems.conflict(KeriAttestationProblems.CEREMONY_INVALID_STATE,
                "Ceremony %s expected state %s but was %s.".formatted(ceremonyId, expected, actual));
    }

    private static ProblemDetail expiredProblem(String ceremonyId) {
        return KeriAttestationProblems.conflict(KeriAttestationProblems.CEREMONY_EXPIRED,
                "Ceremony %s has expired.".formatted(ceremonyId));
    }
}
