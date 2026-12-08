package org.cardanofoundation.lob.app.keri_attestation.domain.core;

/**
 * Raised (in-process) when the wallet didn't answer an ATTEST request in time and the ceremony failed with
 * {@code KERI_WALLET_TIMEOUT}. Lets the target's owner end what it held for the signature, for example
 * release a publishing set, so the user can start again right away instead of waiting for it to expire.
 *
 * <p>Delivered after the failure commits, in the attest request's thread. Listeners must not fail that
 * request: whatever they can't release still expires on its own.
 */
public record AttestationTimedOutEvent(String ceremonyId, String targetType, String targetId,
                                       String organisationId, String userId) {
}
