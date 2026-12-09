package org.cardanofoundation.lob.app.blockchain_common.service_assistance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

import com.bloxbean.cardano.client.common.cbor.CborSerializationUtil;
import com.bloxbean.cardano.client.metadata.MetadataBuilder;
import com.bloxbean.cardano.client.metadata.MetadataMap;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PublishingSetMerkleTest {

    private static List<String> leaves(int count) {
        return IntStream.range(0, count)
                .mapToObj(i -> PublishingSetMerkle.leafDigest(("batch-" + i).getBytes(StandardCharsets.UTF_8)))
                .toList();
    }

    @Test
    void singleBatch_rootIsTheLeafAndPathIsEmpty() {
        List<String> leaves = leaves(1);

        assertThat(PublishingSetMerkle.root(leaves)).isEqualTo(leaves.getFirst());
        assertThat(PublishingSetMerkle.path(leaves, 0)).isEmpty();
        assertThat(PublishingSetMerkle.rootFromPath(leaves.getFirst(), 0, 1, List.of())).isEqualTo(leaves.getFirst());
    }

    @Test
    void digestsAreBlake3Qb64() {
        String leaf = PublishingSetMerkle.leafDigest(new byte[] {1, 2, 3});

        assertThat(leaf).startsWith("E").hasSize(44);
    }

    @Test
    void leafIsTheCip170DigestADocumentSigns() throws Exception {
        // K = 1 must be a plain CIP-170 attestation: the leaf (= root) is the digest a document's ATTEST uses.
        MetadataMap map1447 = MetadataBuilder.createMap();
        map1447.put("type", "REPORT");
        map1447.put("ver", BigInteger.TWO);

        assertThat(PublishingSetMerkle.leafDigest(CborSerializationUtil.serialize(map1447.getMap())))
                .isEqualTo(new Cip170MetadataFactory().digestOf(map1447));
    }

    @ParameterizedTest
    @ValueSource(ints = {2, 3, 4, 5, 7, 8, 13, 100})
    void everyBatchProvesMembershipAtItsPosition(int count) {
        List<String> leaves = leaves(count);
        String root = PublishingSetMerkle.root(leaves);

        for (int i = 0; i < count; i++) {
            List<String> path = PublishingSetMerkle.path(leaves, i);
            assertThat(PublishingSetMerkle.rootFromPath(leaves.get(i), i, count, path))
                    .as("batch %d of %d", i, count)
                    .isEqualTo(root);
        }
    }

    @Test
    void aBatchCannotClaimAnotherPosition() {
        List<String> leaves = leaves(4);
        String root = PublishingSetMerkle.root(leaves);
        List<String> pathOf1 = PublishingSetMerkle.path(leaves, 1);

        assertThat(PublishingSetMerkle.rootFromPath(leaves.get(1), 0, 4, pathOf1)).isNotEqualTo(root);
    }

    @Test
    void tamperedBatchDoesNotReachTheRoot() {
        List<String> leaves = new ArrayList<>(leaves(3));
        String root = PublishingSetMerkle.root(leaves);
        List<String> path = PublishingSetMerkle.path(leaves, 2);
        String tampered = PublishingSetMerkle.leafDigest("batch-2 edited".getBytes(StandardCharsets.UTF_8));

        assertThat(PublishingSetMerkle.rootFromPath(tampered, 2, 3, path)).isNotEqualTo(root);
    }

    @Test
    void orderMatters() {
        List<String> leaves = leaves(3);
        List<String> reversed = new ArrayList<>(leaves);
        java.util.Collections.reverse(reversed);

        assertThat(PublishingSetMerkle.root(leaves)).isNotEqualTo(PublishingSetMerkle.root(reversed));
    }

    @Test
    void oddLevelPromotesInsteadOfDuplicating() {
        // With duplication, [a, b, c] and [a, b, c, c] would share a root.
        List<String> three = leaves(3);
        List<String> four = new ArrayList<>(three);
        four.add(three.get(2));

        assertThat(PublishingSetMerkle.root(three)).isNotEqualTo(PublishingSetMerkle.root(four));
    }

    @Test
    void wrongPathLengthIsRejected() {
        List<String> leaves = leaves(4);
        List<String> path = PublishingSetMerkle.path(leaves, 0);

        String leaf = leaves.get(0);
        List<String> shorter = path.subList(0, 1);
        assertThatThrownBy(() -> PublishingSetMerkle.rootFromPath(leaf, 0, 4, shorter))
                .isInstanceOf(IllegalArgumentException.class);
        List<String> longer = new ArrayList<>(path);
        longer.add(leaves.get(3));
        assertThatThrownBy(() -> PublishingSetMerkle.rootFromPath(leaf, 0, 4, longer))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void emptySetIsRejected() {
        assertThatThrownBy(() -> PublishingSetMerkle.root(List.of())).isInstanceOf(IllegalArgumentException.class);
    }
}
