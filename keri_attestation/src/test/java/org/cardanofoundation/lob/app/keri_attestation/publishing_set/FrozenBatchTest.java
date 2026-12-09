package org.cardanofoundation.lob.app.keri_attestation.publishing_set;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

class FrozenBatchTest {

    @Test
    void batchesWithTheSameRecordsAndBytes_areEqual_evenWithDifferentArrays() {
        FrozenBatch a = new FrozenBatch(List.of("r1"), new byte[] {1, 2, 3});
        FrozenBatch b = new FrozenBatch(List.of("r1"), new byte[] {1, 2, 3});

        assertThat(a).isEqualTo(b).hasSameHashCodeAs(b);
        assertThat(a).isNotEqualTo(new FrozenBatch(List.of("r1"), new byte[] {1, 2, 4}));
        assertThat(a).isNotEqualTo(new FrozenBatch(List.of("r2"), new byte[] {1, 2, 3}));
        assertThat(a).hasToString("FrozenBatch[recordIds=[r1], metadataCbor=010203]");
    }
}
