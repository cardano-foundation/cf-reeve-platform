package org.cardanofoundation.lob.app.keri_attestation.publishing_set;

import java.time.Instant;

/**
 * What a module may put into a frozen manifest besides its own records: the set id and the time of the
 * Publish &amp; Attest click. Both are fixed at prepare, so re-freezing at publish reproduces the bytes.
 */
public record PublishingSetContext(String setId, Instant submittedAt) {
}
