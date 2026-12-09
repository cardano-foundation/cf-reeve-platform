package org.cardanofoundation.lob.app.keri_attestation.publishing_set;

import java.time.LocalDateTime;

/**
 * What the pre-publish modal shows before "Sign in wallet": X records in K Cardano transactions, and the
 * root the wallet will be asked to sign. {@code setId} is the ceremony's target id
 * ({@code targetType = "PUBLISHING_SET"}).
 */
public record PreparedPublishingSet(String setId,
                                    String module,
                                    int recordCount,
                                    int batchCount,
                                    String root,
                                    PublishingSetState state,
                                    LocalDateTime expiresAt) {
}
