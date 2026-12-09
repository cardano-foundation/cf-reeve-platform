package org.cardanofoundation.lob.app.blockchain_common.service_assistance;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import org.springframework.lang.Nullable;

import id.veridian.signify.cesr.Diger;
import id.veridian.signify.cesr.args.RawArgs;
import id.veridian.signify.cesr.util.CoreUtil;

/**
 * The Merkle tree a publishing set is signed over (vLEI epic, decision D2): the wallet approves ONE
 * root, and that root covers the K publish batches (K Cardano transactions) of the set.
 *
 * <p><strong>PROVISIONAL.</strong> The exact encoding is the subject of the set-attestation format
 * spike (LOB-2456-SPIKE) and must be agreed with the CIP-170 authors and the cf-reeve-indexer team.
 * Everything that would change with that agreement is in this one class.
 *
 * <ul>
 *   <li>Hash: Blake3-256, the hash KERI already uses for digests ({@code Cip170MetadataFactory#digestOf}).</li>
 *   <li>Leaf: {@code H(cbor(batch 1447 value))}, exactly the CIP-170 {@code ATTEST} digest a single
 *       record (a document) signs. So with K = 1 the root IS that digest and an attested report is a plain
 *       CIP-170 attestation, verified the same way as a document.</li>
 *   <li>Node: {@code H(0x01 || left || right)}. A leaf can't be passed off as an inner node
 *       (second-preimage): a leaf hashes a CBOR map, whose first byte is never {@code 0x01}.</li>
 *   <li>Odd level: the last node is promoted unchanged to the next level, never duplicated (duplication
 *       lets two different leaf lists produce the same root).</li>
 *   <li>Every value leaving this class is CESR qb64 (Blake3-256 code {@code E}), like every other digest
 *       the wallet sees. With K = 1 the root is the leaf and the path is empty.</li>
 *   <li>K &gt; 1 has no on-chain form yet: CIP-170 {@code ATTEST} carries one digest per transaction, so
 *       how a batch shows its path is the format spike's question.</li>
 * </ul>
 *
 * <p>Pure and stateless.
 */
public final class PublishingSetMerkle {

    static final byte NODE_PREFIX = 0x01;

    private PublishingSetMerkle() {
    }

    /**
     * qb64 leaf digest of one publish batch's frozen label-1447 CBOR bytes: Blake3-256 of exactly those
     * bytes, the CIP-170 {@code ATTEST} digest ({@code Cip170MetadataFactory#digestOf}).
     */
    public static String leafDigest(byte[] batchMetadataCbor) {
        Objects.requireNonNull(batchMetadataCbor, "batchMetadataCbor");

        return qb64(CoreUtil.blake3_256(batchMetadataCbor, 32));
    }

    /** qb64 root over the ordered leaf digests. */
    public static String root(List<String> leafDigests) {
        requireLeaves(leafDigests);

        List<byte[]> level = leafDigests.stream().map(PublishingSetMerkle::raw).toList();
        while (level.size() > 1) {
            level = nextLevel(level);
        }

        return qb64(level.getFirst());
    }

    /**
     * The audit path for leaf {@code index}: the sibling digests from the leaf up to the root, in order.
     * A level where the node has no sibling (odd promotion) contributes nothing to the path; the
     * verifier knows this from {@code index} and {@code count}.
     */
    public static List<String> path(List<String> leafDigests, int index) {
        requireLeaves(leafDigests);
        if (index < 0 || index >= leafDigests.size()) {
            throw new IllegalArgumentException("index %d out of range for %d leaves".formatted(index, leafDigests.size()));
        }

        List<String> path = new ArrayList<>();
        List<byte[]> level = leafDigests.stream().map(PublishingSetMerkle::raw).toList();
        int position = index;
        while (level.size() > 1) {
            int sibling = position ^ 1;
            if (sibling < level.size()) {
                path.add(qb64(level.get(sibling)));
            }
            level = nextLevel(level);
            position = position / 2;
        }

        return List.copyOf(path);
    }

    /**
     * Recomputes the root from one leaf and its path. This is the third-party verification rule: equal to
     * the signed root means this batch is part of what the wallet approved, at this position.
     */
    public static String rootFromPath(String leafDigest, int index, int count, List<String> path) {
        if (count < 1 || index < 0 || index >= count) {
            throw new IllegalArgumentException("index %d / count %d is not a valid position".formatted(index, count));
        }

        byte[] node = raw(leafDigest);
        int position = index;
        int levelSize = count;
        int consumed = 0;
        while (levelSize > 1) {
            int sibling = position ^ 1;
            if (sibling < levelSize) {
                if (consumed >= path.size()) {
                    throw new IllegalArgumentException("path too short for index %d / count %d".formatted(index, count));
                }
                byte[] siblingRaw = raw(path.get(consumed++));
                node = (position % 2 == 0) ? hash(NODE_PREFIX, node, siblingRaw) : hash(NODE_PREFIX, siblingRaw, node);
            }
            position = position / 2;
            levelSize = (levelSize + 1) / 2;
        }
        if (consumed != path.size()) {
            throw new IllegalArgumentException("path too long for index %d / count %d".formatted(index, count));
        }

        return qb64(node);
    }

    private static List<byte[]> nextLevel(List<byte[]> level) {
        List<byte[]> next = new ArrayList<>((level.size() + 1) / 2);
        for (int i = 0; i < level.size(); i += 2) {
            next.add(i + 1 < level.size() ? hash(NODE_PREFIX, level.get(i), level.get(i + 1)) : level.get(i));
        }

        return next;
    }

    private static void requireLeaves(@Nullable List<String> leafDigests) {
        if (leafDigests == null || leafDigests.isEmpty()) {
            throw new IllegalArgumentException("a publishing set has at least one batch");
        }
    }

    private static byte[] hash(byte prefix, byte[]... parts) {
        int length = 1;
        for (byte[] part : parts) {
            length += part.length;
        }
        byte[] input = new byte[length];
        input[0] = prefix;
        int offset = 1;
        for (byte[] part : parts) {
            System.arraycopy(part, 0, input, offset, part.length);
            offset += part.length;
        }

        return CoreUtil.blake3_256(input, 32);
    }

    private static String qb64(byte[] raw) {
        return new Diger(RawArgs.builder().raw(raw).build()).getQb64();
    }

    private static byte[] raw(String qb64) {
        return new Diger(qb64).getRaw();
    }
}
