package org.cardanofoundation.lob.app.keri_attestation.publishing_set;

import java.util.List;
import java.util.Optional;

import org.springframework.http.ProblemDetail;

import io.vavr.control.Either;

import org.cardanofoundation.lob.app.blockchain_common.domain.events.AttestedPublishBatch;

/**
 * Port implemented once per module whose records can be published as an attested publishing set
 * (vLEI epic): {@code REPORT} by reporting today, event sets by funding and ledger batches by
 * accounting core later. {@link PublishingSetService} owns everything generic (locking, freezing, the
 * Merkle root, the wallet ceremony, the freshness re-check); a module only answers "may this user
 * publish these records?" and "what are the exact on-chain bytes of these records?".
 */
public interface PublishingSetModule {

    /** e.g. {@code "REPORT"}. Stored on every set; stable once sets exist. */
    String module();

    /**
     * The records exist in this organisation, are in a publishable state, and the user may publish them.
     * Called at prepare, at the ATTEST step, and again at publish. Never mutates.
     */
    Optional<ProblemDetail> authorize(String organisationId, List<String> recordIds, String userId);

    /**
     * Packs the records into publish batches (one batch = one Cardano transaction) and returns each
     * batch's exact label-1447 CBOR, built from {@code context} and the records' CURRENT data.
     *
     * <p>Must be deterministic: called once at prepare and once more at publish, and the service refuses
     * to publish if the two results differ (the records changed after the wallet signed).
     * {@code recordIds} arrive sorted.
     */
    Either<ProblemDetail, List<FrozenBatch>> freezeBatches(String organisationId, List<String> recordIds,
                                                           PublishingSetContext context);

    /**
     * Publishes the records of a signed set: the module's own "published" transition plus handing each
     * batch to the publisher, exactly as its normal publish does. Called by {@link PublishingSetService}
     * as soon as the wallet's anchor is verified, in the same transaction that consumed the ceremony,
     * so a left result (or an exception) rolls the consumption back and the set can be published later.
     *
     * @param batches one per publish batch, in set order, each carrying its Merkle proof and signature
     * @param userId  the signer, who becomes the publisher of record
     */
    Either<ProblemDetail, Void> publishSigned(String organisationId, List<String> recordIds,
                                              List<AttestedPublishBatch> batches, String userId);
}
