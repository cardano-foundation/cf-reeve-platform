package org.cardanofoundation.lob.app.keri_attestation.publishing_set;

import java.util.List;

import org.springframework.http.ProblemDetail;

import io.vavr.control.Either;

import org.cardanofoundation.lob.app.blockchain_common.domain.events.AttestedPublishBatch;

/**
 * The surface a record-owning module uses for attested publishing. Only exists when
 * {@code lob.keri-attestation.enabled=true}: modules reach it through an {@code ObjectProvider} so
 * their plain publish keeps working without it (decision D6).
 *
 * <p>Flow: {@link #prepare} (records locked, bytes frozen, root computed) → the generic KERI ceremony
 * on target {@code PUBLISHING_SET/<setId>} signs the root → {@link #consumeSigned} inside the module's
 * own publish transaction → the module emits its publish event carrying the returned batches.
 */
public interface PublishingSetApi {

    String TARGET_TYPE = "PUBLISHING_SET";

    Either<ProblemDetail, PreparedPublishingSet> prepare(String organisationId, String module,
                                                         List<String> recordIds, String userId);

    Either<ProblemDetail, PreparedPublishingSet> get(String organisationId, String setId);

    /** Cancel before signing: the records are unlocked, untouched. */
    Either<ProblemDetail, PreparedPublishingSet> release(String organisationId, String setId, String userId);

    /** Whether the record is in a PREPARED, unexpired set (so edit / reprocess / plain publish must wait). */
    boolean isLocked(String module, String recordId);

    /**
     * Checks the set still covers exactly {@code recordIds} of {@code module}, that the records did not
     * change since prepare, consumes the ceremony and marks the set SIGNED. Returns one
     * {@link AttestedPublishBatch} per batch, in set order. Nothing is mutated on a left result.
     */
    Either<ProblemDetail, List<AttestedPublishBatch>> consumeSigned(String organisationId, String setId,
                                                                    String ceremonyId, String module,
                                                                    List<String> recordIds, String userId);
}
