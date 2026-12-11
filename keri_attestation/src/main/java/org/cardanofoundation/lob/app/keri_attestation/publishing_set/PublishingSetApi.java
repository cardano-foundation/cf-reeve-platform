package org.cardanofoundation.lob.app.keri_attestation.publishing_set;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Map;

import javax.annotation.Nullable;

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
 *
 * <p>Multi-signature (LOB-2461): when the organisation's policy needs more than one signature, the
 * creator signs first and the set moves to {@link PublishingSetState#PENDING_SIGNATURES}. Co-signers find
 * it with {@link #pendingSignatures} and each signs the same root through their own ceremony on the same
 * target. When the last one signs, the set is published with the creator's signature on-chain.
 */
public interface PublishingSetApi {

    String TARGET_TYPE = "PUBLISHING_SET";

    /** Problem title when a signature was recorded but the set still needs more (HTTP 202). */
    String PENDING_SIGNATURES = "PUBLISHING_SET_PENDING_SIGNATURES";

    Either<ProblemDetail, PreparedPublishingSet> prepare(String organisationId, String module,
                                                         List<String> recordIds, String userId);

    Either<ProblemDetail, PreparedPublishingSet> get(String organisationId, String setId);

    /** The creator cancels before the set is fully signed: the records are unlocked, untouched. */
    Either<ProblemDetail, PreparedPublishingSet> release(String organisationId, String setId, String userId);

    /**
     * A co-signer refuses to sign (decision D7): the whole session ends, the records are unlocked, and the
     * signatures collected so far no longer count. {@code userName} is kept so the other signers see who
     * rejected it (LOB-2531).
     */
    Either<ProblemDetail, PreparedPublishingSet> reject(String organisationId, String setId, String userId,
            @Nullable String userName);

    /** Sets of this module waiting for signatures that this user may still add. */
    List<PreparedPublishingSet> pendingSignatures(String organisationId, String module, String userId);

    /**
     * LOB-2534: for each record, its most recent publishing set that wasn't released (cancelled, rejected or
     * expired), with the signatures collected. Records never attested are absent from the map. Built with a fixed
     * number of queries, whatever the number of records, so list views can use it.
     */
    Map<String, RecordSigning> latestSigning(String organisationId, String module, Collection<String> recordIds);

    record RecordSigning(String recordId, String setId, PublishingSetState state, LocalDateTime expiresAt,
                         int requiredSignatures, List<PreparedPublishingSet.Signature> signatures) {
    }

    /** Whether the record is in an open (unsigned or partly signed), unexpired set. */
    boolean isLocked(String module, String recordId);

    /**
     * Checks the set still covers exactly {@code recordIds} of {@code module}, that the records did not
     * change since prepare, consumes the ceremony and records the signature. When that completes the
     * required signatures, the set is SIGNED and one {@link AttestedPublishBatch} per batch is returned,
     * in set order. When more signatures are needed, returns a {@link #PENDING_SIGNATURES} problem (202):
     * nothing to publish yet. Nothing is mutated on any other left result.
     */
    Either<ProblemDetail, List<AttestedPublishBatch>> consumeSigned(String organisationId, String setId,
                                                                    String ceremonyId, String module,
                                                                    List<String> recordIds, String userId);

    /**
     * The organisation's policy for this module: how many signatures a new set needs (1 when no policy is set)
     * and whether attestation is mandatory (OPTIONAL when no policy is set).
     */
    SigningPolicy signingPolicy(String organisationId, String module);

    /**
     * @param attestationMode the new mode, or null to keep the current one (OPTIONAL for a new policy)
     */
    Either<ProblemDetail, SigningPolicy> updateSigningPolicy(String organisationId, String module,
                                                             int requiredSignatures,
                                                             @Nullable AttestationMode attestationMode,
                                                             String userId);

    record SigningPolicy(String organisationId, String module, int requiredSignatures,
                         AttestationMode attestationMode) {
    }
}
