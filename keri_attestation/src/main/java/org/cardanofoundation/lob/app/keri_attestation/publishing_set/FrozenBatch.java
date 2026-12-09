package org.cardanofoundation.lob.app.keri_attestation.publishing_set;

import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;

/**
 * One publish batch as frozen by a {@link PublishingSetModule}: the records it carries and the exact
 * label-1447 CBOR bytes it will be published with.
 *
 * <p>Equality and the string form are by content: two batches with the same records and the same bytes are
 * the same batch (a record's own methods would compare the array by reference).
 */
public record FrozenBatch(List<String> recordIds, byte[] metadataCbor) {

    @Override
    public boolean equals(Object other) {
        return this == other || other instanceof FrozenBatch batch
                && Objects.equals(recordIds, batch.recordIds)
                && Arrays.equals(metadataCbor, batch.metadataCbor);
    }

    @Override
    public int hashCode() {
        return 31 * Objects.hashCode(recordIds) + Arrays.hashCode(metadataCbor);
    }

    @Override
    public String toString() {
        return "FrozenBatch[recordIds=" + recordIds + ", metadataCbor="
                + (metadataCbor == null ? "null" : HexFormat.of().formatHex(metadataCbor)) + "]";
    }
}
