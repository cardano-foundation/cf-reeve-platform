package org.cardanofoundation.lob.app.blockchain_publisher.service.publish.module.report;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.stereotype.Service;

import com.bloxbean.cardano.client.metadata.MetadataMap;

import org.cardanofoundation.lob.app.blockchain_common.service_assistance.L1MetadataSections;
import org.cardanofoundation.lob.app.blockchain_common.service_assistance.ReportManifest;
import org.cardanofoundation.lob.app.blockchain_publisher.domain.entity.reports.ReportEntity;
import org.cardanofoundation.lob.app.blockchain_publisher.domain.entity.txs.Organisation;
import org.cardanofoundation.lob.app.organisation.OrganisationPublicApi;

/**
 * Plain (unattested) report manifest, built at dispatch time. The body is {@link ReportManifest}, shared
 * with the API tier that freezes attested reports; only the dispatch-time {@code metadata} header is here.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class API3MetadataSerialiser {
    private final OrganisationPublicApi organisationPublicApi;
    public static final String VERSION = ReportManifest.VERSION;
    private final Clock clock;

    public MetadataMap serialiseToMetadataMap(ReportEntity reportEntity,
                                              long creationSlot) {
        Optional<org.cardanofoundation.lob.app.organisation.domain.entity.Organisation> byOrganisationId =
                organisationPublicApi.findByOrganisationId(reportEntity.getOrganisationId());
        if (byOrganisationId.isEmpty()) {
            throw new IllegalArgumentException("Organisation not found for id: %s".formatted(reportEntity.getOrganisationId()));
        }
        Organisation organisation = Organisation.fromOrganisationEntity(byOrganisationId.get());

        return ReportManifest.toMetadataMap(
                L1MetadataSections.metadataSection(creationSlot, Instant.now(clock), VERSION),
                L1MetadataSections.orgSection(
                        organisation.getId(),
                        organisation.getName(),
                        organisation.getTaxIdNumber(),
                        organisation.getCurrencyId(),
                        organisation.getCountryCode()),
                new ReportManifest.Fields(
                        reportEntity.getReportTemplateType().name(),
                        reportEntity.getIntervalType().name(),
                        reportEntity.getYear(),
                        reportEntity.getDataMode().name(),
                        reportEntity.getReportVer(),
                        reportEntity.getPeriod(),
                        reportEntity.getReportStandard(),
                        reportEntity.getReportData()));
    }
}
