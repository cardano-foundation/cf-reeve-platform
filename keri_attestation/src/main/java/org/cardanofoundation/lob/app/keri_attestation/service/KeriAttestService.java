package org.cardanofoundation.lob.app.keri_attestation.service;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Service;

import id.veridian.signify.app.Exchanging.ExchangeMessageResult;
import id.veridian.signify.app.coring.Operations;
import id.veridian.signify.exception.SignifyInterruptedException;
import id.veridian.signify.generated.keria.model.HabState;
import id.veridian.signify.generated.keria.model.KeyStateRecord;
import io.vavr.control.Either;

import org.cardanofoundation.lob.app.keri_attestation.config.KeriAttestationClient;
import org.cardanofoundation.lob.app.keri_attestation.config.KeriAttestationProperties;
import org.cardanofoundation.lob.app.keri_attestation.domain.core.AttestationDigest;
import org.cardanofoundation.lob.app.keri_attestation.domain.core.AttestationTimedOutEvent;
import org.cardanofoundation.lob.app.keri_attestation.domain.core.CeremonyState;
import org.cardanofoundation.lob.app.keri_attestation.domain.entity.KeriAttestationCeremonyEntity;
import org.cardanofoundation.lob.app.keri_attestation.domain.entity.KeriIdentityLinkEntity;
import org.cardanofoundation.lob.app.keri_attestation.domain.view.CeremonyView;
import org.cardanofoundation.lob.app.keri_attestation.repository.KeriIdentityLinkRepository;
import org.cardanofoundation.lob.app.keri_attestation.service.KelAnchorVerifier.AnchorCandidate;
import org.cardanofoundation.lob.app.keri_attestation.service.KeriNotificationCorrelator.CorrelatedNotification;

/**
 * Drives the ATTEST step SYNCHRONOUSLY, in the request thread — the same treatment as
 * {@link KeriCredentialService#presentCredential}: freezes the target's metadata via its
 * {@link AttestationTargetProvider}, sends a remotesign anchoring request to the linked wallet AID,
 * waits IN-THREAD for the wallet's confirmed KEL interaction event, verifies it actually anchors the
 * expected digest, and advances the ceremony to {@code ATTEST_ANCHORED} before returning — all in
 * {@link #attest}, the only entry point. There is no longer a background continuation to dispatch to:
 * a crash mid-flight simply abandons this one HTTP request, leaving the ceremony at
 * {@code ATTEST_REQUESTED} for a retry (or the cleanup sweep) to resolve.
 */
@Service
@RequiredArgsConstructor
@Slf4j
@ConditionalOnProperty(prefix = "lob.keri-attestation.keria", name = "url")
public class KeriAttestService {

    private static final String REMOTESIGN_TOPIC = "remotesign";
    private static final String REMOTESIGN_REQUEST_ROUTE = "/remotesign/ixn/req";
    /** The ref's own route as it appears on the exn ({@code r}); the notification may carry it prefixed. */
    private static final String REMOTESIGN_REF_ROUTE = "/remotesign/ixn/ref";
    private static final List<String> REMOTESIGN_REF_ROUTES =
            List.of(REMOTESIGN_REF_ROUTE, "/exn" + REMOTESIGN_REF_ROUTE);

    /** Short wait before re-sending, to catch a late-arriving matching notification. Deliberately
     *  much shorter than {@link KeriAttestationProperties#remotesignTimeout()}, since it only catches
     *  a reply that arrived after a previous attempt gave up but before the user hit retry. */
    private static final Duration RETRY_PRECHECK_TIMEOUT = Duration.ofSeconds(2);

    private static final int KEY_STATE_QUERY_ATTEMPTS = 5;
    private static final long KEY_STATE_QUERY_WAIT_MILLIS = 10_000L;

    /** The {@code KERI_DATETIME} pattern — see
     *  {@link KeriCredentialService#KERI_DATETIME}'s javadoc for why this is passed explicitly rather
     *  than left to the pinned signify jar's own null-datetime fallback. */
    private static final DateTimeFormatter KERI_DATETIME =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSSSS'+00:00'");

    private final KeriAttestationClient client;
    private final KeriAgentService agentService;
    private final RemotesignRequestFactory kedFactory;
    private final AttestationTargetProviderRegistry providerRegistry;
    private final KeriNotificationCorrelator correlator;
    private final CeremonyService ceremonyService;
    private final KeriIdentityLinkRepository identityLinkRepository;
    private final KeriAttestationProperties properties;
    private final KeriOobiService oobiService;
    private final KelAnchorVerifier anchorVerifier;
    private final ApplicationEventPublisher eventPublisher;

    /**
     * Orchestrates the ATTEST step end-to-end, SYNCHRONOUSLY, for a single controller call: {@link
     * CeremonyService#beginStep} from {@code AUTH_BEGIN_CONFIRMED} to {@code ATTEST_REQUESTED} → a
     * short retry pre-check for a late-arriving ref → authorize the target → freeze/digest it → build
     * the saidified remotesign KED ({@link RemotesignRequestFactory}) → send it → wait IN-THREAD for the
     * wallet's ref → resolve and verify the anchoring KEL event → complete the step. Every wire step
     * logs at INFO so a stalled live run shows exactly where it stopped.
     *
     * @return {@link Either#right} with the ceremony's final view once ATTEST_ANCHORED is reached;
     *         {@link Either#left} with the problem on any failure — the ceremony is always left in a
     *         terminal ({@code FAILED}) or successfully-advanced ({@code ATTEST_ANCHORED}) state before
     *         this method returns, never stuck at {@code ATTEST_REQUESTED}.
     */
    public Either<ProblemDetail, CeremonyView> attest(String ceremonyId, String organisationId, String userId,
            boolean retry) {
        Either<ProblemDetail, KeriAttestationCeremonyEntity> begun = ceremonyService.beginStep(ceremonyId, organisationId,
                userId, CeremonyState.AUTH_BEGIN_CONFIRMED, CeremonyState.ATTEST_REQUESTED, retry);
        if (begun.isLeft()) {
            return Either.left(begun.getLeft());
        }
        KeriAttestationCeremonyEntity ceremony = begun.get();
        int generation = ceremony.getAttemptGeneration();

        Optional<KeriIdentityLinkEntity> linkOpt = identityLinkRepository.findById(userId);
        if (linkOpt.isEmpty() || linkOpt.get().getAid() == null) {
            return failAttest(ceremonyId, generation, KeriAttestationProblems.IDENTITY_NOT_LINKED,
                    "User %s has no linked identity to attest with.".formatted(userId));
        }
        WalletContact wallet = new WalletContact(userId, linkOpt.get().getAid(), linkOpt.get().getOobiUrl());

        if (retry && ceremony.getRequestExnSaid() != null) {
            Optional<Either<ProblemDetail, CeremonyView>> resumed = resumeFromLateRef(ceremony, ceremonyId, generation, wallet);
            if (resumed.isPresent()) {
                return resumed.get();
            }
        }

        Either<ProblemDetail, AttestationDigest> digest = prepareDigest(ceremony, ceremonyId, generation, userId);
        if (digest.isLeft()) {
            return Either.left(digest.getLeft());
        }

        Either<ProblemDetail, String> floorSequence = establishKelFloor(ceremonyId, generation, wallet);
        if (floorSequence.isLeft()) {
            return Either.left(floorSequence.getLeft());
        }

        // Snapshot the remotesign-ref notifications already sitting in the agent's queue BEFORE sending
        // this request. The wait below excludes them, so a leftover unread ref from an earlier
        // failed/timed-out attempt (which resolveAndComplete never marked/deleted, since that only
        // happens on success) cannot be claimed as THIS request's reply — which would otherwise resolve
        // against the current payload SAID, find no matching ixn, and fail with ATTEST_SEAL_MISMATCH
        // before the wallet has even signed.
        Set<String> preexistingRefs = correlator.outstandingNoteIds(REMOTESIGN_REF_ROUTES);

        Either<ProblemDetail, SentRequest> sent = sendRemotesignRequest(ceremonyId, generation, wallet.aid(), digest.get());
        if (sent.isLeft()) {
            return Either.left(sent.getLeft());
        }

        log.info("waiting for remotesign ref (routes {})", REMOTESIGN_REF_ROUTES);
        Optional<CorrelatedNotification> ref = correlator.awaitByRoute(REMOTESIGN_REF_ROUTES,
                properties.remotesignTimeout(), preexistingRefs,
                answersRemotesignRequest(sent.get().requestExnSaid(), wallet.aid()));
        if (ref.isEmpty()) {
            Either<ProblemDetail, CeremonyView> failed = failAttest(ceremonyId, generation,
                    KeriAttestationProblems.KERI_WALLET_TIMEOUT,
                    "Timed out waiting for the wallet's remotesign ref." + walletDeliveryHint());
            // The target's owner releases what it held for this signature (e.g. a publishing set).
            eventPublisher.publishEvent(new AttestationTimedOutEvent(ceremonyId, ceremony.getTargetType(),
                    ceremony.getTargetId(), ceremony.getOrganisationId(), userId));
            return failed;
        }
        log.info("remotesign ref received {}", ref.get().exnSaid());

        return resolveAndComplete(ceremonyId, generation, wallet, sent.get().payloadSaid(), floorSequence.get(),
                ref.get());
    }

    /** The linked wallet being attested with: its owner, AID and (possibly absent) OOBI URL. */
    private record WalletContact(String userId, String aid, String oobiUrl) {
    }

    /** The SAIDs of a remotesign request that has been sent: the request exn's and its payload's. */
    private record SentRequest(String payloadSaid, String requestExnSaid) {
    }

    /**
     * Retry pre-check: before re-sending, look for a late-arriving ref for whatever was
     * sent on a previous attempt. Only a ref answering THAT persisted request is claimed (see
     * answersRemotesignRequest), but — unlike the main wait in {@link #attest} — it cannot be given an
     * exclude snapshot, because the late ref it is looking for is itself pre-existing. So it is still
     * resumed ONLY IF it actually anchors THIS ceremony's payload.
     * A non-anchoring ref must not fail the ceremony: that would loop forever on the same undeleted
     * debris (a failed resolve never marks/deletes it), so it falls through to re-sending. A fresh
     * (non-retry) call, or a retry whose previous attempt never sent anything, has no requestExnSaid yet
     * and never gets here.
     *
     * @return the result to return from {@link #attest}, or empty to fall through to re-sending
     */
    private Optional<Either<ProblemDetail, CeremonyView>> resumeFromLateRef(KeriAttestationCeremonyEntity ceremony,
            String ceremonyId, int generation, WalletContact wallet) {
        Optional<CorrelatedNotification> lateRef = correlator.awaitByRoute(REMOTESIGN_REF_ROUTES,
                RETRY_PRECHECK_TIMEOUT, Set.of(), answersRemotesignRequest(ceremony.getRequestExnSaid(), wallet.aid()));
        if (lateRef.isEmpty()) {
            return Optional.empty();
        }
        if (ceremony.getKelFloorSequence() == null) {
            // F4: a pre-upgrade ceremony with no floor must hard-fail, never resume or re-send.
            return Optional.of(failAttest(ceremonyId, generation, KeriAttestationProblems.ATTEST_SEAL_MISMATCH,
                    "no sequence floor recorded — re-attest"));
        }
        Optional<Map<String, Object>> anchor = Optional.empty();
        try {
            refreshWalletContact(wallet.userId(), wallet.aid(), wallet.oobiUrl());
            anchor = locateAnchoringEvent(wallet.aid(), ceremony.getPayloadSaid(),
                    ceremony.getKelFloorSequence(), lateRef.get());
        } catch (InterruptedException e) {
            // Match the rest of this class's interrupt convention: abort promptly rather than
            // falling through into a fresh send + long main wait.
            Thread.currentThread().interrupt();
            return Optional.of(failAttest(ceremonyId, generation, KeriAttestationProblems.ATTEST_REQUEST_FAILED,
                    "Interrupted during the ATTEST retry pre-check."));
        } catch (Exception e) {
            log.warn("retry pre-check verification errored for ceremony {}: {} — re-sending", ceremonyId,
                    e.getMessage());
        }
        if (anchor.isPresent()) {
            log.info("remotesign ref received {} (late, resumed from retry)", lateRef.get().exnSaid());
            return Optional.of(completeAnchored(ceremonyId, wallet.userId(), generation, wallet.aid(), anchor.get(),
                    lateRef.get()));
        }
        log.info("retry pre-check: a claimed ref did not anchor payload {} — re-sending", ceremony.getPayloadSaid());
        return Optional.empty();
    }

    /**
     * Authorizes the target via its {@link AttestationTargetProvider}, freezes its metadata into a
     * digest and persists that digest on the ceremony.
     */
    private Either<ProblemDetail, AttestationDigest> prepareDigest(KeriAttestationCeremonyEntity ceremony,
            String ceremonyId, int generation, String userId) {
        Optional<AttestationTargetProvider> providerOpt = providerRegistry.forType(ceremony.getTargetType());
        if (providerOpt.isEmpty()) {
            return Either.left(failAttest(ceremonyId, generation, KeriAttestationProblems.ATTEST_REQUEST_FAILED,
                    "No AttestationTargetProvider registered for target type %s."
                            .formatted(ceremony.getTargetType())).getLeft());
        }
        AttestationTargetProvider provider = providerOpt.get();

        Optional<ProblemDetail> authFailure = provider.authorize(ceremony.getTargetId(), userId);
        if (authFailure.isPresent()) {
            return Either.left(failAttestWith(ceremonyId, generation, authFailure.get()));
        }

        Either<ProblemDetail, AttestationDigest> digestResult =
                provider.prepareDigest(ceremony.getTargetId(), ceremonyId);
        if (digestResult.isLeft()) {
            return Either.left(failAttestWith(ceremonyId, generation, digestResult.getLeft()));
        }
        AttestationDigest digest = digestResult.get();
        boolean digestPersisted = ceremonyService.updateWaitingStepData(ceremonyId, generation,
                CeremonyState.ATTEST_REQUESTED, c -> {
                    c.setMetadataDigest(digest.digestQb64());
                    c.setMetadataLabel(digest.metadataLabel());
                });
        if (!digestPersisted) {
            return Either.left(staleCeremonyProblem(ceremonyId));
        }
        return Either.right(digest);
    }

    /**
     * Refreshes the wallet contact, then queries the wallet's CURRENT KEL sequence and persists it as the
     * ceremony's floor.
     */
    private Either<ProblemDetail, String> establishKelFloor(String ceremonyId, int generation, WalletContact wallet) {
        // Re-resolve the wallet's OOBI before BOTH the floor query and the send. A contact
        // resolved once at pairing goes stale when the wallet rotates keys or its KERIA endpoints
        // change; KERIA then accepts the exn but has nowhere to route it, so the wallet never shows
        // the signing request and this step can only time out. Credential presentation already does
        // this before its own send — the ATTEST send is the one path that did not.
        refreshWalletContact(wallet.userId(), wallet.aid(), wallet.oobiUrl());

        // query the wallet's CURRENT KEL sequence and persist it as a floor BEFORE the
        // remotesign request is sent. resolveAndComplete requires any accepted anchoring event to be
        // strictly after this floor — without it, an old KEL event that happens to carry the same
        // metadata digest (e.g. left over from a prior attestation of identical content) could satisfy a
        // fresh request that the wallet never actually acted on.
        Optional<String> floorSequence = queryLatestSequenceWithRetries(wallet.aid());
        if (floorSequence.isEmpty()) {
            return Either.left(failAttest(ceremonyId, generation, KeriAttestationProblems.ATTEST_REQUEST_FAILED,
                    "Failed to query the wallet's current KEL sequence to establish an anchor floor.").getLeft());
        }
        boolean floorPersisted = ceremonyService.updateWaitingStepData(ceremonyId, generation,
                CeremonyState.ATTEST_REQUESTED, c -> c.setKelFloorSequence(floorSequence.get()));
        if (!floorPersisted) {
            return Either.left(staleCeremonyProblem(ceremonyId));
        }
        return Either.right(floorSequence.get());
    }

    /** Builds the saidified remotesign KED, persists its SAIDs on the ceremony, then sends it. */
    private Either<ProblemDetail, SentRequest> sendRemotesignRequest(String ceremonyId, int generation,
            String walletAid, AttestationDigest digest) {
        try {
            Optional<HabState> senderOpt = client.client().identifiers().get(agentService.agentName());
            if (senderOpt.isEmpty()) {
                return Either.left(failAttest(ceremonyId, generation, KeriAttestationProblems.ATTEST_REQUEST_FAILED,
                        "No local HabState found for agent identifier %s.".formatted(agentService.agentName()))
                        .getLeft());
            }

            // Wallet contract: the payload itself is saidified before it is ever
            // sent, and that payload SAID (not the raw metadataDigest) is what the wallet is expected to
            // anchor as the interaction-event seal — see RemotesignRequestFactory's javadoc.
            Map<String, Object> ked = kedFactory.anchorRequestKed(walletAid, digest.metadataLabel(), digest.digestQb64());
            String payloadSaid = (String) ked.get("d");
            ExchangeMessageResult built = client.client().exchanges().createExchangeMessage(senderOpt.get(),
                    REMOTESIGN_REQUEST_ROUTE, ked, Map.of(), walletAid, nowKeriTimestamp(), null);

            // Persist BEFORE the send completes: the SAID is deterministic from
            // the built (not-yet-sent) exn, matching KeriCredentialService#sendApply's idiom.
            String requestExnSaid = (String) built.exn().getKed().get("d");
            boolean exnPersisted = ceremonyService.updateWaitingStepData(ceremonyId, generation,
                    CeremonyState.ATTEST_REQUESTED, c -> {
                        c.setRequestExnSaid(requestExnSaid);
                        c.setPayloadSaid(payloadSaid);
                    });
            if (!exnPersisted) {
                return Either.left(staleCeremonyProblem(ceremonyId));
            }

            client.client().exchanges().sendFromEvents(agentService.agentName(), REMOTESIGN_TOPIC, built.exn(),
                    built.sigs(), built.atc(), List.of(walletAid));
            log.info("remotesign request sent to {}", walletAid);
            return Either.right(new SentRequest(payloadSaid, requestExnSaid));
        } catch (SignifyInterruptedException e) {
            Thread.currentThread().interrupt();
            return Either.left(failAttest(ceremonyId, generation, KeriAttestationProblems.ATTEST_REQUEST_FAILED,
                    "Interrupted while sending the ATTEST remotesign request: " + e.getMessage()).getLeft());
        } catch (Exception e) {
            log.warn("Failed to send ATTEST remotesign request for ceremony {}: {}", ceremonyId, e.getMessage());
            return Either.left(failAttest(ceremonyId, generation, KeriAttestationProblems.ATTEST_REQUEST_FAILED,
                    "Failed to send the ATTEST remotesign request: " + e.getMessage()).getLeft());
        }
    }

    /** Fails the step with a problem the target provider produced, returning that same problem. */
    private ProblemDetail failAttestWith(String ceremonyId, int generation, ProblemDetail problem) {
        ceremonyService.failStep(ceremonyId, generation, CeremonyState.ATTEST_REQUESTED, problem.getTitle(),
                problem.getDetail());
        return problem;
    }

    /**
     * Whether a fetched remotesign ref answers the request {@code requestExnSaid}. The wallet builds its
     * ref with {@code createExchangeMessage(hab, "/remotesign/ixn/ref", {sn}, [], recipient, _, requestSaid)},
     * so the exn itself carries {@code p} = our request's SAID, {@code i} = the wallet and {@code rp} = our
     * agent. Mirrors cip113's {@code matchesRemoteSignRef}; the correlator additionally checks that the
     * exn is the one its notification announced ({@code exn.d == note.a.d}).
     */
    private Predicate<Map<String, Object>> answersRemotesignRequest(String requestExnSaid, String walletAid) {
        String agentAid = agentService.agentPrefix();
        return exn -> REMOTESIGN_REF_ROUTE.equals(exn.get("r"))
                && requestExnSaid != null && requestExnSaid.equals(exn.get("p"))
                && Objects.equals(walletAid, exn.get("i"))
                && agentAid != null && agentAid.equals(exn.get("rp"));
    }

    // --- from a correlated ref, locate + verify the anchoring KEL event, then complete ---

    /**
     * Locates and verifies the anchoring KEL event from the correlated ref rather than from the latest
     * key state alone, checked against {@code floorSequence}:
     * <ol>
     *   <li>If the ref exn payload yields an explicit candidate ({@link #extractCandidate}), that
     *       candidate MUST resolve to a KEL event whose sequence is <b>strictly after</b>
     *       {@code floorSequence} AND whose seal contains {@code payloadSaid}. If it doesn't — wrong
     *       event, at-or-before the floor, or simply not found — this fails immediately with
     *       {@code ATTEST_SEAL_MISMATCH}; there is no fallback shopping for a different event once an
     *       explicit candidate is on the table.</li>
     *   <li>If the ref exn payload yields no candidate at all, this falls back to a <b>bounded</b> scan
     *       of {@code ixn} events strictly after {@code floorSequence} and at or before the wallet's
     *       current key-state sequence, looking for one whose seal contains {@code payloadSaid}.</li>
     * </ol>
     * <p>A {@code null} floor hard-fails before the candidate or the KEL is even looked at; it can
     * only occur for a ceremony that reached {@code ATTEST_REQUESTED} before the column existed.
     */
    private Either<ProblemDetail, CeremonyView> resolveAndComplete(String ceremonyId, int generation,
            WalletContact wallet, String payloadSaid, String floorSequence, CorrelatedNotification ref) {
        String userId = wallet.userId();
        String walletAid = wallet.aid();
        try {
            if (floorSequence == null) {
                return failAttest(ceremonyId, generation, KeriAttestationProblems.ATTEST_SEAL_MISMATCH,
                        "no sequence floor recorded — re-attest");
            }
            refreshWalletContact(userId, walletAid, wallet.oobiUrl());
            Optional<Map<String, Object>> event = locateAnchoringEvent(walletAid, payloadSaid, floorSequence, ref);
            if (event.isEmpty()) {
                return failAttest(ceremonyId, generation, KeriAttestationProblems.ATTEST_SEAL_MISMATCH,
                        ("No interaction (ixn) event strictly after the floor sequence and at or before the wallet's "
                                + "current key state anchored payload SAID %s (checked the wallet ref's explicit "
                                + "candidate and a bounded scan).").formatted(payloadSaid));
            }
            return completeAnchored(ceremonyId, userId, generation, walletAid, event.get(), ref);
        } catch (Exception e) {
            interruptIfNeeded(e);
            log.warn("Failed to resolve ATTEST anchor for ceremony {}: {}", ceremonyId, e.getMessage());
            return failAttest(ceremonyId, generation, KeriAttestationProblems.ATTEST_SEAL_MISMATCH,
                    "Error verifying the wallet's anchor: " + e.getMessage());
        }
    }

    /**
     * Re-resolves the wallet's OOBI on our agent right before its KEL is read (user-directed fix). The
     * wallet is on a DIFFERENT KERIA by design, so our agent's view of the wallet's KEL can lag the ixn
     * the wallet just anchored in response to the remotesign request — reading it without refreshing
     * would miss that event and fail ATTEST_SEAL_MISMATCH even though the wallet DID sign. Re-resolving
     * the OOBI refreshes the contact's key state / endpoints so the subsequent {@link #fetchKel} /
     * key-state query sees the fresh interaction event, and so an outbound exn can actually be routed
     * to the wallet's current mailbox. Best-effort and with no ceremony side effects: a resolve failure
     * (or a link with no stored OOBI) is logged and the caller proceeds on whatever state the agent
     * already has — mirrors {@code KeriCredentialService}'s own pre-presentation re-resolve.
     */
    private void refreshWalletContact(String userId, String walletAid, String walletOobiUrl) {
        if (walletOobiUrl == null || walletOobiUrl.isBlank()) {
            return;
        }
        log.info("re-resolving wallet OOBI (aid {})", walletAid);
        Either<ProblemDetail, Void> refreshed = oobiService.refreshResolve(userId, walletOobiUrl, walletAid);
        if (refreshed.isLeft()) {
            log.warn("wallet OOBI re-resolve failed (proceeding best-effort on current state): {}",
                    refreshed.getLeft().getDetail());
        } else {
            log.info("wallet OOBI re-resolved");
        }
    }

    /**
     * Locates the wallet KEL interaction (ixn) event that anchors {@code payloadSaid} strictly after
     * {@code floorSequence} for this {@code ref}: first honoring the ref's explicit anchoring-event
     * candidate ({@link #extractCandidate}) if it has one — with no fallback to a scan once a candidate
     * is on the table — otherwise a bounded scan up to the wallet's current key state. Empty when none
     * verifies (wrong/missing candidate, sequence at or before the floor, or seal missing the payload
     * SAID). Pure (no ceremony side effects), so callers can use it to decide whether a claimed ref is
     * genuinely this ceremony's anchor before acting on it — the retry pre-check relies on this to avoid
     * failing the ceremony on a stale, non-matching ref.
     */
    private Optional<Map<String, Object>> locateAnchoringEvent(String walletAid, String payloadSaid,
            String floorSequence, CorrelatedNotification ref) throws Exception {
        AnchorCandidate candidate = extractCandidate(ref.exn());
        // Refresh the agent's view of the wallet's KEL BEFORE reading it, and for BOTH branches.
        //
        // fetchIxnEvents and keyStates().get() both answer from THIS agent's local store, and the wallet
        // signed its interaction event moments ago on a DIFFERENT KERIA. Without an explicit network
        // query that event is simply not here yet, and the attestation fails ATTEST_SEAL_MISMATCH even
        // though the wallet did sign — blaming the wallet for what is our own stale read.
        //
        // Reading the KEL first and refreshing afterwards (as this did) is the same mistake in slow
        // motion, and worse for being subtle: the scan's upper bound would be refreshed while the
        // events it scans are not, so the bound would admit exactly the event the list is missing.
        Optional<String> currentSequence = queryLatestSequenceWithRetries(walletAid);
        List<Map<String, Object>> ixnEvents = anchorVerifier.fetchIxnEvents(walletAid);
        if (!candidate.isEmpty()) {
            return KelAnchorVerifier.locateCandidate(ixnEvents, candidate)
                    .filter(event -> KelAnchorVerifier.satisfiesFloorAndDigest(event, floorSequence, payloadSaid));
        }
        return currentSequence.flatMap(cs -> KelAnchorVerifier.scanForSealMatch(ixnEvents, floorSequence, cs, payloadSaid));
    }

    /**
     * Completes the ATTEST step from a verified anchoring {@code event}: persists the KEL coordinates and
     * the attester AID, then — only on a successful, non-superseded transition — marks the ref
     * notification consumed.
     *
     * <p>The persisted {@code attesterAid} is the {@code walletAid} resolved from the identity link
     * before the wait began, which makes {@code ConsumedAttestation.aid} immutable once anchored: a
     * later relink changes the link's current AID but never this ceremony's attester. On a stale
     * compare-and-set the notification is left unread so the winning attempt can still claim it.
     */
    private Either<ProblemDetail, CeremonyView> completeAnchored(String ceremonyId, String userId, int generation,
            String walletAid, Map<String, Object> event, CorrelatedNotification ref) {
        String sequence = String.valueOf(event.get("s"));
        String eventSaid = String.valueOf(event.get("d"));
        log.info("anchor verified: seq={}, eventSaid={}", sequence, eventSaid);
        boolean completed = ceremonyService.completeStep(ceremonyId, generation, CeremonyState.ATTEST_REQUESTED,
                CeremonyState.ATTEST_ANCHORED, c -> {
                    c.setKelSequence(sequence);
                    c.setKelEventSaid(eventSaid);
                    c.setAttesterAid(walletAid);
                });
        if (!completed) {
            return Either.left(staleCeremonyProblem(ceremonyId));
        }
        log.info("attest step complete");
        correlator.markAndDelete(ref.notificationId());
        return ceremonyService.get(ceremonyId, userId);
    }

    // --- candidate extraction from the ref exn payload ---

    @SuppressWarnings("unchecked")
    private static AnchorCandidate extractCandidate(Map<String, Object> exn) {
        Object a = exn.get("a");
        if (!(a instanceof Map<?, ?> payload)) {
            return AnchorCandidate.EMPTY;
        }
        Object said = ((Map<String, Object>) payload).get("d");
        Object sequence = ((Map<String, Object>) payload).get("s");
        return new AnchorCandidate(said instanceof String s ? s : null,
                sequence != null ? String.valueOf(sequence) : null);
    }

    // --- key-state fallback: bounded retries confirming KEL availability ---

    private Optional<String> queryLatestSequenceWithRetries(String aid) {
        Duration delay = properties.keyStateRetryInitialDelay();
        for (int attempt = 1; attempt <= KEY_STATE_QUERY_ATTEMPTS; attempt++) {
            try {
                // The query is a NETWORK call and must stay one: keyStates().get() answers from the
                // agent's local store and can never observe an event the wallet has only just signed.
                KeriOperations.requireNotFailed(client.client().operations().wait(
                        client.client().keyStates().query(aid, null), boundedKeyStateWait()), "key-state query");
                Optional<KeyStateRecord> state = client.client().keyStates().get(aid);
                if (state.isPresent() && state.get().getS() != null) {
                    return Optional.of(state.get().getS());
                }
            } catch (Exception e) {
                log.warn("Key-state query attempt {}/{} for AID {} failed: {}", attempt, KEY_STATE_QUERY_ATTEMPTS,
                        aid, e.getMessage());
            }
            if (attempt < KEY_STATE_QUERY_ATTEMPTS) {
                try {
                    Thread.sleep(delay.toMillis());
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    return Optional.empty();
                }
                delay = properties.keyStateRetryInterval();
            }
        }
        return Optional.empty();
    }

    private static Operations.WaitOptions boundedKeyStateWait() {
        return Operations.WaitOptions.builder()
                .abortSignal(Operations.AbortSignal.builder().timeout(KEY_STATE_QUERY_WAIT_MILLIS).build())
                .build();
    }

    // --- internals ---

    private Either<ProblemDetail, CeremonyView> failAttest(String ceremonyId, int generation, String title,
            String detail) {
        ceremonyService.failStep(ceremonyId, generation, CeremonyState.ATTEST_REQUESTED, title, detail);
        return Either.left(KeriAttestationProblems.unprocessable(title, detail));
    }

    /**
     * Restores the interrupt flag when {@code e} is an interruption in EITHER form.
     *
     * <p>Both kinds have to be named. {@code Thread.sleep} still raises the checked
     * {@link InterruptedException}, but a signify client call now wraps one in
     * {@link SignifyInterruptedException} — which extends {@code RuntimeException}, not
     * {@code InterruptedException}. Testing only the checked type therefore matches nothing the client
     * throws any more: the interrupt is caught by the surrounding {@code catch (Exception e)}, reported
     * as an ordinary step failure, and the flag is silently dropped — so a caller polling or sleeping
     * afterwards keeps going to its full timeout instead of stopping.
     */
    private static void interruptIfNeeded(Exception e) {
        if (e instanceof InterruptedException || e instanceof SignifyInterruptedException) {
            Thread.currentThread().interrupt();
        }
    }

    /** See {@link #KERI_DATETIME}'s javadoc. */
    private static String nowKeriTimestamp() {
        return KERI_DATETIME.format(LocalDateTime.now(ZoneOffset.UTC));
    }

    /** The guarded update found the ceremony no longer waiting on {@code ATTEST_REQUESTED}: a
     *  concurrent retry or sweep transition beat this attempt to it. */
    private static ProblemDetail staleCeremonyProblem(String ceremonyId) {
        return KeriAttestationProblems.conflict(KeriAttestationProblems.CEREMONY_INVALID_STATE,
                "Ceremony %s is no longer waiting on the expected step.".formatted(ceremonyId));
    }

    /**
     * A wallet timeout almost always means the wallet could not deliver its reply back to us, not that
     * the user did nothing. The wallet resolves our agent AID once, at pairing; if that AID has since
     * changed — a new {@code identifier-name}, a new {@code bran}, or a recreated KERIA keystore — the
     * wallet still displays our request (we resolve ITS OOBI to push) but its KERIA has no endpoints
     * for the sender and silently drops the reply. Nothing in the IPEX apply tells the wallet our OOBI:
     * {@code exn.a.oobiUrl} is deliberately the credential schema server.
     *
     * <p>So the timeout message names the AID the wallet must have resolved, turning a silent dead end
     * into something an operator can check in one step.
     */
    private String walletDeliveryHint() {
        return " The wallet may be unable to reach this backend: it must have resolved agent AID %s (OOBI %s). "
                .formatted(agentService.agentPrefix(), agentService.agentOobi())
                + "If that AID changed since the wallet was paired, re-resolve this OOBI in the wallet and retry.";
    }

}
