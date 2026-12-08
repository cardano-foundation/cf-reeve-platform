package org.cardanofoundation.lob.app.reporting.service.attestation;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Component;

import io.vavr.control.Either;

import org.cardanofoundation.lob.app.blockchain_common.domain.events.AttestedPublishBatch;
import org.cardanofoundation.lob.app.reporting.dto.events.PublishReportEvent;
import org.cardanofoundation.lob.app.reporting.model.entity.ReportEntity;
import org.cardanofoundation.lob.app.reporting.repository.ReportingRepository;
import org.cardanofoundation.lob.app.reporting.util.Constants;
import org.cardanofoundation.lob.app.support.security.AuthenticationUserService;

/**
 * The report half of an attested publish, shared by the server-side path (right after the wallet
 * anchors, {@link ReportPublishingSetModule#publishSigned}) and the client fallback
 * ({@link ReportAttestedPublishService#publish}): row lock, the plain publish's checks, mark the report
 * published, and hand its signed batch to the publisher. Callers run it in the transaction that
 * consumed the ceremony.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ReportAttestedPublisher {

    private final ReportingRepository reportRepository;
    private final AuthenticationUserService authenticationUserService;
    private final ApplicationEventPublisher applicationEventPublisher;

    /** The plain publish's checks, under a row lock. Nothing is changed. */
    public Either<ProblemDetail, ReportEntity> lockPublishable(String organisationId, String reportId) {
        Optional<ReportEntity> reportO = reportRepository.findByOrganisationIdAndIdForUpdate(organisationId, reportId);
        if (reportO.isEmpty()) {
            return Either.left(problem(HttpStatus.NOT_FOUND, Constants.REPORT_NOT_FOUND,
                    Constants.REPORT_WITH_ID_S_DOES_NOT_EXIST.formatted(reportId)));
        }
        ReportEntity report = reportO.get();
        if (!report.isReadyToPublish()) {
            return Either.left(problem(HttpStatus.BAD_REQUEST, Constants.REPORT_NOT_READY_TO_PUBLISH,
                    "Report with ID %s is not ready to be published".formatted(reportId)));
        }
        if (report.isLedgerDispatchApproved()) {
            return Either.left(problem(HttpStatus.BAD_REQUEST, Constants.REPORT_ALREADY_PUBLISHED,
                    "Report with ID %s has already been published".formatted(reportId)));
        }

        return Either.right(report);
    }

    public ReportEntity markPublished(ReportEntity report, List<AttestedPublishBatch> batches) {
        if (batches.size() != 1) {
            throw new IllegalStateException("A report publishing set must have exactly one batch, got " + batches.size());
        }
        report.setReportStandard(report.getReportTemplate().getReportStandard());
        report.setLedgerDispatchApproved(true);
        report.setLedgerDispatchDate(LocalDateTime.now());
        report.setPublishedBy(authenticationUserService.getCurrentUser());
        ReportEntity saved = reportRepository.save(report);

        PublishReportEvent event = PublishReportEvent.fromEntity(saved);
        event.setAttestation(batches.getFirst());
        applicationEventPublisher.publishEvent(event);

        log.info("Report {} published with vLEI attestation (set {}, signer {})", saved.getId(),
                batches.getFirst().setId(), batches.getFirst().aid());

        return saved;
    }

    static ProblemDetail problem(HttpStatus status, String title, String detail) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setTitle(title);
        return problem;
    }
}
