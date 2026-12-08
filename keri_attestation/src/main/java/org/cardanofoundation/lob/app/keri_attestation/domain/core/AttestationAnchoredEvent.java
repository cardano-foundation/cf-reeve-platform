package org.cardanofoundation.lob.app.keri_attestation.domain.core;

/**
 * Raised (in-process) the moment a ceremony reaches {@link CeremonyState#ATTEST_ANCHORED}: the user's
 * wallet has signed and the anchor is verified. Lets the target's owner finish the job server-side
 * instead of depending on the browser that started the ceremony to still be open.
 *
 * <p>Delivered after the transition commits. Listeners run in the attest request's thread, so the
 * caller's security context is available, but they must not fail that request: a listener that cannot
 * finish leaves the ceremony ATTEST_ANCHORED, and the client can still complete it the old way.
 */
public record AttestationAnchoredEvent(String ceremonyId, String targetType, String targetId,
                                       String organisationId, String userId) {
}
