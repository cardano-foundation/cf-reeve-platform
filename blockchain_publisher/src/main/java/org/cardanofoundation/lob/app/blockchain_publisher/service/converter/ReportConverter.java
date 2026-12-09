package org.cardanofoundation.lob.app.blockchain_publisher.service.converter;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.stereotype.Service;

import org.cardanofoundation.lob.app.blockchain_publisher.domain.entity.reports.ReportEntity;
import org.cardanofoundation.lob.app.blockchain_publisher.domain.entity.txs.L1SubmissionData;
import org.cardanofoundation.lob.app.blockchain_publisher.service.BlockchainPublishStatusMapper;
import org.cardanofoundation.lob.app.reporting.dto.events.PublishReportEvent;

@Service
@Slf4j
@RequiredArgsConstructor
public class ReportConverter {

    private final BlockchainPublishStatusMapper blockchainPublishStatusMapper;

    public ReportEntity convertToDbDetached(PublishReportEvent event) {
        return ReportEntity.builder()
                .id(event.getId())
                .organisationId(event.getOrganisationId())
                .reportTemplateType(event.getReportTemplateType())
                .reportTemplateVer(event.getReportTemplateVer())
                .reportVer(event.getReportVer())
                .intervalType(event.getIntervalType())
                .period(event.getPeriod())
                .year(event.getYear())
                .dataMode(event.getDataMode())
                .reportData(event.getReportData())
                .reportStandard(event.getReportStandard())
                .attestation(event.getAttestation())
                .l1SubmissionData(L1SubmissionData.builder()
                .publishStatus(blockchainPublishStatusMapper.convert(event.getDispatchStatus()))
                .build())
                .build();
    }

}
