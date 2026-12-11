package org.cardanofoundation.lob.app.reporting.service.attestation;

import java.util.List;
import java.util.Optional;

import javax.annotation.Nullable;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import io.vavr.control.Either;

import org.cardanofoundation.lob.app.blockchain_common.domain.LedgerDispatchStatus;
import org.cardanofoundation.lob.app.blockchain_common.domain.events.AttestedPublishBatch;
import org.cardanofoundation.lob.app.blockchain_common.service_assistance.ReportManifest;
import org.cardanofoundation.lob.app.keri_attestation.publishing_set.AttestationMode;
import org.cardanofoundation.lob.app.keri_attestation.publishing_set.PreparedPublishingSet;
import org.cardanofoundation.lob.app.keri_attestation.publishing_set.PublishingSetApi;
import org.cardanofoundation.lob.app.keri_attestation.publishing_set.PublishingSetState;
import org.cardanofoundation.lob.app.reporting.dto.AttestationPolicyView;
import org.cardanofoundation.lob.app.reporting.dto.ReportResponseDto;
import org.cardanofoundation.lob.app.reporting.dto.events.RetryReportBroadcastEvent;
import org.cardanofoundation.lob.app.reporting.mapper.ReportMapper;
import org.cardanofoundation.lob.app.reporting.model.entity.ReportEntity;
import org.cardanofoundation.lob.app.reporting.repository.ReportingRepository;
import org.cardanofoundation.lob.app.support.security.KeycloakSecurityHelper;

/**
 * Publish &amp; Attest for one report (vLEI epic, phase 1, single signer):
 * <ol>
 *   <li>{@link #prepare}: the report is locked and frozen into a publishing set (K = 1); the modal shows
 *       the root.</li>
 *   <li>The frontend runs the existing KERI ceremony on {@code PUBLISHING_SET/<setId>}; the wallet
 *       anchors the root.</li>
 *   <li>{@link #publish}: row lock, the same checks as a plain publish, then the set is consumed (records
 *       unchanged + ceremony valid) and the report is published with its attested batch on the event.</li>
 * </ol>
 * Unattested publishing ({@code ReportingService#publish}) is untouched (decision D6).
 */
@Slf4j
@Service
@Transactional
@RequiredArgsConstructor
public class ReportAttestedPublishService {

    public static final String ATTESTATION_UNAVAILABLE = "ATTESTATION_UNAVAILABLE";
    public static final String REPORT_BROADCAST_NOT_FAILED = "REPORT_BROADCAST_NOT_FAILED";

    private final ReportingRepository reportRepository;
    private final ReportMapper reportMapper;
    private final KeycloakSecurityHelper securityHelper;
    private final ReportAttestedPublisher reportAttestedPublisher;
    private final ObjectProvider<PublishingSetApi> publishingSetApiProvider;
    private final ReportAttestationPolicyGuard attestationPolicyGuard;
    private final ApplicationEventPublisher applicationEventPublisher;

    public Either<ProblemDetail, PreparedPublishingSet> prepare(String organisationId, String reportId) {
        Optional<ProblemDetail> notConfigured = attestationPolicyGuard.checkVleiConfigured(organisationId);
        if (notConfigured.isPresent()) {
            return Either.left(notConfigured.get());
        }

        return api().flatMap(api -> api.prepare(organisationId, ReportManifest.MODULE, List.of(reportId),
                securityHelper.getCurrentUserId()));
    }

    @Transactional(readOnly = true)
    public Either<ProblemDetail, PreparedPublishingSet> get(String organisationId, String publishingSetId) {
        return api().flatMap(api -> api.get(organisationId, publishingSetId));
    }

    public Either<ProblemDetail, PreparedPublishingSet> release(String organisationId, String publishingSetId) {
        return api().flatMap(api -> api.release(organisationId, publishingSetId, securityHelper.getCurrentUserId()));
    }

    /** Multi-signature: a co-signer refuses; the session ends and the report is unlocked, unchanged. */
    public Either<ProblemDetail, PreparedPublishingSet> reject(String organisationId, String publishingSetId) {
        return api().flatMap(api -> api.reject(organisationId, publishingSetId,
                securityHelper.getCurrentUserId(), securityHelper.getCurrentUser()));
    }

    /** Multi-signature: the report sets waiting for the current user's signature. */
    @Transactional(readOnly = true)
    public Either<ProblemDetail, List<PreparedPublishingSet>> pendingSignatures(String organisationId) {
        return api().map(api -> api.pendingSignatures(organisationId, ReportManifest.MODULE,
                securityHelper.getCurrentUserId()));
    }

    /**
     * The Reports attestation policy and whether vLEI is configured. Without keri_attestation it still answers,
     * as the default policy with vleiConfigured false, so the modal can show its Unconfigured state.
     */
    @Transactional(readOnly = true)
    public Either<ProblemDetail, AttestationPolicyView> signingPolicy(String organisationId) {
        boolean configured = attestationPolicyGuard.isVleiConfigured(organisationId);
        PublishingSetApi api = publishingSetApiProvider.getIfAvailable();
        if (api == null) {
            return Either.right(new AttestationPolicyView(organisationId, ReportManifest.MODULE, 1,
                    AttestationMode.OPTIONAL, false));
        }

        return Either.right(toView(api.signingPolicy(organisationId, ReportManifest.MODULE), configured));
    }

    /** MANDATORY is refused until vLEI is configured: otherwise nobody in the organisation could publish a report. */
    public Either<ProblemDetail, AttestationPolicyView> updateSigningPolicy(String organisationId, int requiredSignatures,
                                                                          @Nullable AttestationMode attestationMode) {
        boolean configured = attestationPolicyGuard.isVleiConfigured(organisationId);
        if (attestationMode == AttestationMode.MANDATORY && !configured) {
            return Either.left(attestationPolicyGuard.checkVleiConfigured(organisationId).orElseThrow());
        }

        return api().flatMap(api -> api.updateSigningPolicy(organisationId, ReportManifest.MODULE, requiredSignatures,
                        attestationMode, securityHelper.getCurrentUserId()))
                .map(policy -> toView(policy, configured));
    }

    private static AttestationPolicyView toView(PublishingSetApi.SigningPolicy policy, boolean configured) {
        return new AttestationPolicyView(policy.organisationId(), policy.module(), policy.requiredSignatures(),
                policy.attestationMode(), configured);
    }

    /**
     * LOB-2526 Retry Broadcast. Only for a published report whose broadcast failed: the publisher sends its failed
     * transactions again with the same signed data. The report isn't changed and nobody signs again; transactions
     * already on-chain are never sent twice.
     */
    public Either<ProblemDetail, ReportResponseDto> retryBroadcast(String organisationId, String reportId) {
        Optional<ReportEntity> found = reportRepository.findByOrganisationIdAndId(organisationId, reportId);
        if (found.isEmpty()) {
            return Either.left(ReportAttestedPublisher.problem(HttpStatus.NOT_FOUND, "REPORT_NOT_FOUND",
                    "Report %s not found.".formatted(reportId)));
        }
        ReportEntity report = found.get();
        if (!report.isLedgerDispatchApproved() || report.getLedgerDispatchStatus() != LedgerDispatchStatus.FAILED) {
            return Either.left(ReportAttestedPublisher.problem(HttpStatus.CONFLICT, REPORT_BROADCAST_NOT_FAILED,
                    "Report %s has no failed broadcast to retry (status %s).".formatted(reportId, report.getLedgerDispatchStatus())));
        }

        applicationEventPublisher.publishEvent(new RetryReportBroadcastEvent(organisationId, reportId,
                securityHelper.getCurrentUserId()));
        log.info("Retry broadcast requested for report {} in organisation {}", reportId, organisationId);

        return Either.right(reportMapper.toResponseDto(report));
    }

    /**
     * Client fallback. Normally the set is already published server-side the moment the wallet
     * anchors (PublishingSetAnchoredListener); this covers the case where that could not complete, and
     * answers success when it already did.
     */
    public Either<ProblemDetail, ReportResponseDto> publish(String organisationId, String reportId,
                                                            String publishingSetId, String attestationCeremonyId) {
        Either<ProblemDetail, PublishingSetApi> apiE = api();
        if (apiE.isLeft()) {
            return Either.left(apiE.getLeft());
        }
        PublishingSetApi publishingSets = apiE.get();

        Either<ProblemDetail, PreparedPublishingSet> set = publishingSets.get(organisationId, publishingSetId);
        if (set.isRight() && set.get().state() == PublishingSetState.SIGNED) {
            return reportRepository.findByOrganisationIdAndId(organisationId, reportId)
                    .filter(ReportEntity::isLedgerDispatchApproved)
                    .<Either<ProblemDetail, ReportResponseDto>>map(report -> Either.right(reportMapper.toResponseDto(report)))
                    .orElseGet(() -> Either.left(ReportAttestedPublisher.problem(HttpStatus.CONFLICT,
                            "PUBLISHING_SET_INVALID_STATE", "Publishing set %s is already signed for another report."
                                    .formatted(publishingSetId))));
        }
        if (set.isRight() && set.get().state() == PublishingSetState.PENDING_SIGNATURES
                && set.get().signatures().stream().anyMatch(s -> s.userId().equals(securityHelper.getCurrentUserId()))) {
            // Already recorded server-side when the wallet anchored: nothing to publish until the co-signers sign.
            return Either.left(problem(HttpStatus.ACCEPTED, PublishingSetApi.PENDING_SIGNATURES,
                    "Signature recorded: %d of %d. The report is published once the remaining signers sign."
                            .formatted(set.get().signatureCount(), set.get().requiredSignatures())));
        }

        Either<ProblemDetail, ReportEntity> publishable = reportAttestedPublisher.lockPublishable(organisationId, reportId);
        if (publishable.isLeft()) {
            return Either.left(publishable.getLeft());
        }

        // Fail closed and mutate nothing on any left: records unchanged since prepare, then the ceremony.
        Either<ProblemDetail, List<AttestedPublishBatch>> signed = publishingSets.consumeSigned(organisationId,
                publishingSetId, attestationCeremonyId, ReportManifest.MODULE, List.of(reportId),
                securityHelper.getCurrentUserId());
        if (signed.isLeft()) {
            return Either.left(signed.getLeft());
        }

        return Either.right(reportMapper.toResponseDto(reportAttestedPublisher.markPublished(publishable.get(), signed.get())));
    }

    private Either<ProblemDetail, PublishingSetApi> api() {
        PublishingSetApi api = publishingSetApiProvider.getIfAvailable();
        if (api == null) {
            return Either.left(problem(HttpStatus.UNPROCESSABLE_ENTITY, ATTESTATION_UNAVAILABLE,
                    "Attested publishing requires the keri_attestation module; it is not enabled in this deployment."));
        }
        return Either.right(api);
    }

    private static ProblemDetail problem(HttpStatus status, String title, String detail) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setTitle(title);
        return problem;
    }
}
