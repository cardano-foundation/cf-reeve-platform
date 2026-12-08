package org.cardanofoundation.lob.app.blockchain_common.domain.events;

import java.util.List;

/**
 * One publish batch (= one Cardano transaction) of a signed publishing set, as handed to
 * {@code blockchain_publisher} (vLEI epic, decisions D1-D4).
 *
 * <p>Module-agnostic on purpose: a report sends one of these (K = 1), an event set or a ledger batch
 * will send K of them. The publisher never rebuilds an attested manifest: it publishes
 * {@link #metadataCborHex} verbatim, after proving those bytes lead to the root the wallet signed.
 * Carried on the publish event (not looked up) so the publisher needs no access to
 * {@code keri_attestation} or the owning module — they may run in another process.
 *
 * @param setId           publishing set id, also inside the frozen manifest's {@code metadata.set_id}.
 * @param batchIndex      0-based position of this batch in the set.
 * @param batchCount      K, the number of batches in the set.
 * @param root            qb64 Merkle root the wallet signed ({@code PublishingSetMerkle}).
 * @param merklePath      qb64 sibling digests from this batch's leaf up to {@link #root}.
 * @param metadataTag     label the frozen manifest is published under (1447).
 * @param metadataCborHex the frozen manifest: exact CBOR bytes, lowercase hex.
 * @param aid             wallet AID that signed.
 * @param payloadSaid     SAID of the remotesign payload the wallet's KEL anchors; becomes {@code 170.d}.
 * @param kelSequence     KEL sequence of the anchoring event; becomes {@code 170.s}.
 */
public record AttestedPublishBatch(String setId,
                                   int batchIndex,
                                   int batchCount,
                                   String root,
                                   List<String> merklePath,
                                   String metadataTag,
                                   String metadataCborHex,
                                   String aid,
                                   String payloadSaid,
                                   String kelSequence) {
}
