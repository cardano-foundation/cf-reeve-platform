package org.cardanofoundation.lob.app.keri_attestation.publishing_set;

/**
 * <pre>
 * PREPARED -&gt; SIGNED               (creator signed, and that met the required signatures; batches handed to the publisher)
 * PREPARED -&gt; PENDING_SIGNATURES   (creator signed; more signatures required)
 * PENDING_SIGNATURES -&gt; SIGNED     (the last required co-signer signed)
 * PREPARED | PENDING_SIGNATURES -&gt; RELEASED   (cancelled by the creator, rejected by a co-signer, or expired)
 * </pre>
 * Broadcast progress (per batch: submitted / confirmed / ERROR) is tracked by the publisher, not here.
 */
public enum PublishingSetState {
    PREPARED,
    PENDING_SIGNATURES,
    SIGNED,
    RELEASED;

    /** Waiting for a signature: the records stay locked. */
    public boolean isOpen() {
        return this == PREPARED || this == PENDING_SIGNATURES;
    }
}
