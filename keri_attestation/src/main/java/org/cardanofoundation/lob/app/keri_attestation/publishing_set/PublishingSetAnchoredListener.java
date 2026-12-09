package org.cardanofoundation.lob.app.keri_attestation.publishing_set;

import java.util.Optional;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import org.cardanofoundation.lob.app.keri_attestation.domain.core.AttestationAnchoredEvent;
import org.cardanofoundation.lob.app.keri_attestation.domain.core.AttestationTimedOutEvent;

/**
 * Publishes a publishing set the moment its wallet signature is verified, for every module: the
 * browser that started the ceremony no longer has to stay open to make the publish call.
 *
 * <p>Never fails the attest request: if publishing cannot complete, the ceremony stays
 * ATTEST_ANCHORED and the client's existing publish call is the fallback.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PublishingSetAnchoredListener {

    private final PublishingSetService publishingSetService;

    // fallbackExecution: the ceremony transition may commit outside a surrounding transaction
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onAnchored(AttestationAnchoredEvent event) {
        if (!PublishingSetApi.TARGET_TYPE.equals(event.targetType())) {
            return;
        }
        try {
            Optional<ProblemDetail> problem = publishingSetService.publishOnAnchor(event.ceremonyId(),
                    event.targetId(), event.userId());
            problem.ifPresent(p -> log.warn("Publishing set {} was not published after anchoring (ceremony {}): {} {}",
                    event.targetId(), event.ceremonyId(), p.getTitle(), p.getDetail()));
        } catch (PublishingSetService.ServerSidePublishFailed e) {
            log.warn("Publishing set {} could not be published after anchoring (ceremony {}): {}",
                    event.targetId(), event.ceremonyId(), e.getMessage());
        } catch (RuntimeException e) {
            log.error("Unexpected error publishing set {} after anchoring (ceremony {})",
                    event.targetId(), event.ceremonyId(), e);
        }
    }

    /** The wallet didn't sign in time: release the set right away so the user can start again (LOB-2501). */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onTimedOut(AttestationTimedOutEvent event) {
        if (!PublishingSetApi.TARGET_TYPE.equals(event.targetType())) {
            return;
        }
        try {
            publishingSetService.releaseAfterWalletTimeout(event.organisationId(), event.targetId(), event.userId())
                    .peek(set -> log.info("Publishing set {} released after the wallet timed out (ceremony {})",
                            event.targetId(), event.ceremonyId()))
                    .peekLeft(p -> log.info("Publishing set {} not released after the wallet timed out (ceremony {}): {} {}",
                            event.targetId(), event.ceremonyId(), p.getTitle(), p.getDetail()));
        } catch (RuntimeException e) {
            log.error("Unexpected error releasing publishing set {} after a wallet timeout (ceremony {})",
                    event.targetId(), event.ceremonyId(), e);
        }
    }
}
