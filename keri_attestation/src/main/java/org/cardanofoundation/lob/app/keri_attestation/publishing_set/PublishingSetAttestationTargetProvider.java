package org.cardanofoundation.lob.app.keri_attestation.publishing_set;

import java.util.Optional;

import lombok.RequiredArgsConstructor;

import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Component;

import io.vavr.control.Either;

import org.cardanofoundation.lob.app.keri_attestation.domain.core.AttestationDigest;
import org.cardanofoundation.lob.app.keri_attestation.service.AttestationTargetProvider;

/**
 * The one generic target type for Reports, Project Reporting and (later) Ledger
 * (LOB-2457-BE-attestation-ceremony): {@code PUBLISHING_SET/<setId>}. The wallet anchors the set's
 * Merkle root, so a single approval covers all K Cardano transactions of the set.
 *
 * <p>Unlike {@code DOCUMENT}, nothing is frozen here: the set was frozen at prepare. The digest handed to
 * the ceremony is the root, and it is stable for the life of the set, which makes this trivially
 * idempotent per {@code (setId, ceremonyId)}.
 */
@Component
@RequiredArgsConstructor
public class PublishingSetAttestationTargetProvider implements AttestationTargetProvider {

    private final PublishingSetService publishingSetService;

    @Override
    public String targetType() {
        return PublishingSetApi.TARGET_TYPE;
    }

    @Override
    public Optional<ProblemDetail> authorize(String targetId, String userId) {
        return publishingSetService.authorizeSigning(targetId, userId);
    }

    @Override
    public Optional<String> organisationId(String targetId) {
        return publishingSetService.find(targetId).map(PublishingSetEntity::getOrganisationId);
    }

    @Override
    public Either<ProblemDetail, AttestationDigest> prepareDigest(String targetId, String ceremonyId) {
        return publishingSetService.find(targetId)
                // PREPARED for the creator, PENDING_SIGNATURES for co-signers: all sign the same root.
                .filter(set -> set.getState().isOpen())
                .<Either<ProblemDetail, AttestationDigest>>map(set ->
                        Either.right(new AttestationDigest(set.getRoot(), set.getMetadataLabel())))
                .orElseGet(() -> Either.left(PublishingSetProblems.conflict(
                        PublishingSetProblems.PUBLISHING_SET_INVALID_STATE,
                        "Publishing set %s is not awaiting a signature.".formatted(targetId))));
    }
}
