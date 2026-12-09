package org.cardanofoundation.lob.app.reporting.service.attestation;

import java.util.Optional;

import lombok.RequiredArgsConstructor;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Component;

import org.cardanofoundation.lob.app.blockchain_common.service_assistance.ReportManifest;
import org.cardanofoundation.lob.app.keri_attestation.publishing_set.PublishingSetApi;

/**
 * Decision D8: while a report sits in a publishing set awaiting its signature, it cannot be edited,
 * reprocessed, rejected, deleted or published the plain way. With keri_attestation disabled there are no
 * sets, so nothing is ever locked.
 */
@Component
@RequiredArgsConstructor
public class ReportPublishingLockGuard {

    public static final String REPORT_LOCKED_FOR_ATTESTATION = "REPORT_LOCKED_FOR_ATTESTATION";

    private final ObjectProvider<PublishingSetApi> publishingSetApi;

    public Optional<ProblemDetail> checkNotLocked(String reportId) {
        PublishingSetApi api = publishingSetApi.getIfAvailable();
        if (api == null || !api.isLocked(ReportManifest.MODULE, reportId)) {
            return Optional.empty();
        }
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT,
                "Report %s is awaiting a vLEI signature; cancel the signing or wait for it to finish.".formatted(reportId));
        problem.setTitle(REPORT_LOCKED_FOR_ATTESTATION);
        return Optional.of(problem);
    }
}
