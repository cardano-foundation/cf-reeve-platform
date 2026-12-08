package org.cardanofoundation.lob.app.reporting.service.attestation;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import co.nstant.in.cbor.CborException;
import com.bloxbean.cardano.client.common.cbor.CborSerializationUtil;
import com.bloxbean.cardano.client.metadata.MetadataMap;
import io.vavr.control.Either;

import org.cardanofoundation.lob.app.blockchain_common.domain.events.AttestedPublishBatch;
import org.cardanofoundation.lob.app.blockchain_common.service_assistance.L1MetadataSections;
import org.cardanofoundation.lob.app.blockchain_common.service_assistance.ReportManifest;
import org.cardanofoundation.lob.app.keri_attestation.publishing_set.FrozenBatch;
import org.cardanofoundation.lob.app.keri_attestation.publishing_set.PublishingSetContext;
import org.cardanofoundation.lob.app.keri_attestation.publishing_set.PublishingSetModule;
import org.cardanofoundation.lob.app.organisation.OrganisationPublicApiIF;
import org.cardanofoundation.lob.app.organisation.domain.entity.Organisation;
import org.cardanofoundation.lob.app.reporting.model.entity.ReportEntity;
import org.cardanofoundation.lob.app.reporting.model.entity.ReportFieldEntity;
import org.cardanofoundation.lob.app.reporting.repository.ReportingRepository;
import org.cardanofoundation.lob.app.reporting.util.Constants;
import org.cardanofoundation.lob.app.support.security.access.PermissionChecker;

/**
 * The {@code REPORT} module of the attested publishing set. A report is always exactly one publish batch
 * (one Cardano transaction), so a report set has K = 1 and its root is the batch's leaf digest.
 *
 * <p>The frozen manifest is the same {@link ReportManifest} body the publisher uses for a plain report,
 * with the attested header instead of the dispatch-time one. The report standard is taken from the
 * template, exactly as {@code ReportingService#publish} stamps it on the report at publish time.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ReportPublishingSetModule implements PublishingSetModule {

    private final ReportingRepository reportRepository;
    private final OrganisationPublicApiIF organisationPublicApi;
    private final ReportAttestedPublisher reportAttestedPublisher;
    private final PermissionChecker permissions;

    @Override
    public String module() {
        return ReportManifest.MODULE;
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<ProblemDetail> authorize(String organisationId, List<String> recordIds, String userId) {
        // The wallet endpoints only need vlei_wallet:use; signing a report needs reports:attest.
        if (!permissions.can(organisationId, "reports", "attest")) {
            return Optional.of(problem(HttpStatus.FORBIDDEN, "REPORT_ATTEST_NOT_ALLOWED",
                    "You are not allowed to publish and attest reports of organisation %s.".formatted(organisationId)));
        }
        return loadPublishable(organisationId, recordIds).fold(Optional::of, report -> Optional.empty());
    }

    @Override
    @Transactional(readOnly = true)
    public Either<ProblemDetail, List<FrozenBatch>> freezeBatches(String organisationId, List<String> recordIds,
                                                                  PublishingSetContext context) {
        return loadPublishable(organisationId, recordIds).flatMap(report -> {
            Optional<Organisation> organisation = organisationPublicApi.findByOrganisationId(organisationId);
            if (organisation.isEmpty()) {
                return Either.left(problem(HttpStatus.UNPROCESSABLE_ENTITY, "ORGANISATION_NOT_FOUND",
                        "Organisation %s not found.".formatted(organisationId)));
            }
            MetadataMap manifest = toAttestedManifest(report, organisation.get(), context);
            try {
                byte[] cbor = CborSerializationUtil.serialize(manifest.getMap());

                return Either.right(List.of(new FrozenBatch(List.of(report.getId()), cbor)));
            } catch (CborException e) {
                log.error("Could not CBOR-serialise the attested manifest of report {}", report.getId(), e);
                return Either.left(problem(HttpStatus.INTERNAL_SERVER_ERROR, "ERROR_SERIALISING_METADATA",
                        "Could not serialise report %s: %s".formatted(report.getId(), e.getMessage())));
            }
        });
    }

    @Override
    public Either<ProblemDetail, Void> publishSigned(String organisationId, List<String> recordIds,
                                                     List<AttestedPublishBatch> batches, String userId) {
        if (recordIds.size() != 1) {
            return Either.left(problem(HttpStatus.UNPROCESSABLE_ENTITY, "ONE_REPORT_PER_SET",
                    "A report publishing set holds exactly one report, got %d.".formatted(recordIds.size())));
        }
        return reportAttestedPublisher.lockPublishable(organisationId, recordIds.getFirst())
                .map(report -> {
                    reportAttestedPublisher.markPublished(report, batches);
                    return null;
                });
    }

    static MetadataMap toAttestedManifest(ReportEntity report, Organisation org, PublishingSetContext context) {
        return ReportManifest.toMetadataMap(
                // LEI: null until organisations carry one (LOB-2457-BE-signer-validation).
                L1MetadataSections.attestedSetMetadataSection(ReportManifest.ATTESTED_VERSION, ReportManifest.MODULE,
                        context.submittedAt(), context.setId(), null),
                L1MetadataSections.orgSection(org.getId(), org.getName(), org.getTaxIdNumber(),
                        org.getCurrencyId(), org.getCountryCode()),
                new ReportManifest.Fields(
                        report.getReportTemplate().getReportTemplateType().name(),
                        report.getIntervalType().name(),
                        report.getYear(),
                        report.getDataMode().name(),
                        report.getVer(),
                        report.getPeriod(),
                        report.getReportTemplate().getReportStandard(),
                        reportData(report.getFields(), new LinkedHashMap<>())));
    }

    /** Same tree as {@code PublishReportEvent#extractReportData}, with leaves as {@code {v, _o}} maps. */
    private static Map<String, Object> reportData(List<ReportFieldEntity> fields, Map<String, Object> into) {
        for (ReportFieldEntity field : fields) {
            if (field.getChildFields().isEmpty()) {
                Map<String, Object> leaf = new LinkedHashMap<>();
                leaf.put("v", field.getValue());
                leaf.put("_o", field.getFieldTemplate().getFieldOrder());
                into.put(field.getFieldTemplate().getName(), leaf);
            } else {
                Map<String, Object> section = new HashMap<>();
                section.put("_o", field.getFieldTemplate().getFieldOrder());
                reportData(field.getChildFields(), section);
                into.put(field.getFieldTemplate().getName(), section);
            }
        }

        return into;
    }

    private Either<ProblemDetail, ReportEntity> loadPublishable(String organisationId, List<String> recordIds) {
        if (recordIds.size() != 1) {
            return Either.left(problem(HttpStatus.UNPROCESSABLE_ENTITY, "ONE_REPORT_PER_SET",
                    "A report publishing set holds exactly one report, got %d.".formatted(recordIds.size())));
        }
        String reportId = recordIds.getFirst();
        Optional<ReportEntity> found = reportRepository.findByOrganisationIdAndId(organisationId, reportId);
        if (found.isEmpty()) {
            return Either.left(problem(HttpStatus.NOT_FOUND, Constants.REPORT_NOT_FOUND,
                    Constants.REPORT_WITH_ID_S_DOES_NOT_EXIST.formatted(reportId)));
        }
        ReportEntity report = found.get();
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

    private static ProblemDetail problem(HttpStatus status, String title, String detail) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setTitle(title);
        return problem;
    }
}
