package org.cardanofoundation.lob.app.keri_attestation.publishing_set;

/**
 * <pre>
 * PREPARED -&gt; SIGNED     (ceremony consumed, batches handed to the publisher)
 * PREPARED -&gt; RELEASED   (cancelled, or expired and lazily released)
 * </pre>
 * Broadcast progress (per batch: submitted / confirmed / ERROR) is tracked by the publisher, not here.
 */
public enum PublishingSetState {
    PREPARED,
    SIGNED,
    RELEASED
}
