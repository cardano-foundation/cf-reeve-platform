package org.cardanofoundation.lob.app.keri_attestation.publishing_set;

import java.util.List;

/**
 * One publish batch as frozen by a {@link PublishingSetModule}: the records it carries and the exact
 * label-1447 CBOR bytes it will be published with.
 */
public record FrozenBatch(List<String> recordIds, byte[] metadataCbor) {
}
