package org.cardanofoundation.lob.app.keri_attestation.publishing_set;

import java.time.LocalDateTime;
import java.util.List;

/**
 * What the pre-publish modal and the co-sign list show: X records in K Cardano transactions, the root
 * every signer signs, and the signatures collected so far ("X of Y signed"). {@code setId} is the
 * ceremony's target id ({@code targetType = "PUBLISHING_SET"}).
 */
public record PreparedPublishingSet(String setId,
                                    String module,
                                    List<String> recordIds,
                                    int recordCount,
                                    int batchCount,
                                    String root,
                                    PublishingSetState state,
                                    LocalDateTime expiresAt,
                                    String createdBy,
                                    int requiredSignatures,
                                    List<Signature> signatures,
                                    String rejectedBy,
                                    String rejectedByName) {

    /** One collected signature: the audit trail (who, which wallet identifier, when, and as whom - LOB-2534). */
    public record Signature(String userId, String aid, String payloadSaid, String kelSequence,
                            LocalDateTime signedAt, boolean onChain, String signerName, String credentialType) {
    }

    public int signatureCount() {
        return signatures.size();
    }
}
