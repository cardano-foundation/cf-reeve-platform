package org.cardanofoundation.lob.app.blockchain_publisher.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import org.cardanofoundation.lob.app.blockchain_common.domain.events.AttestedPublishBatch;
import org.cardanofoundation.lob.app.blockchain_publisher.domain.core.BlockchainPublishStatus;
import org.cardanofoundation.lob.app.blockchain_publisher.domain.entity.reports.ReportEntity;
import org.cardanofoundation.lob.app.blockchain_publisher.domain.entity.txs.L1SubmissionData;

@ExtendWith(MockitoExtension.class)
class ReportEntityRepositoryGatewayTest {

    @Mock
    private ReportEntityRepository reportEntityRepository;

    @InjectMocks
    private ReportEntityRepositoryGateway gateway;

    private static AttestedPublishBatch batch(String setId) {
        return new AttestedPublishBatch(setId, 0, 1, "Eroot", List.of(), "1447", "a0", "Eaid", "Esaid", "7", List.of());
    }

    private static ReportEntity stored(AttestedPublishBatch attestation, Map<String, Object> data) {
        ReportEntity entity = ReportEntity.builder()
                .id("report-1")
                .organisationId("org-1")
                .reportData(data)
                .attestation(attestation)
                .build();
        entity.setL1SubmissionData(Optional.of(L1SubmissionData.builder()
                .publishStatus(BlockchainPublishStatus.STORED).build()));
        return entity;
    }

    @Test
    void newReport_isSaved() {
        ReportEntity incoming = stored(null, Map.of("k", "v"));
        when(reportEntityRepository.findById("report-1")).thenReturn(Optional.empty());

        gateway.storeReportV2IfNew(incoming);

        verify(reportEntityRepository).save(incoming);
    }

    @Test
    void unattestedPublish_neverDowngradesAnAttestedReport() {
        ReportEntity existing = stored(batch("set-1"), Map.of("frozen", "signed"));
        when(reportEntityRepository.findById("report-1")).thenReturn(Optional.of(existing));

        gateway.storeReportV2IfNew(stored(null, Map.of("plain", "unsigned")));

        assertThat(existing.getAttestation()).contains(batch("set-1"));
        assertThat(existing.getReportData()).containsEntry("frozen", "signed").doesNotContainKey("plain");
        verify(reportEntityRepository, never()).save(any());
    }

    @Test
    void redeliveredAttestedPublish_keepsTheAttestation() {
        ReportEntity existing = stored(batch("set-1"), Map.of("frozen", "signed"));
        when(reportEntityRepository.findById("report-1")).thenReturn(Optional.of(existing));

        gateway.storeReportV2IfNew(stored(batch("set-1"), Map.of("frozen", "signed")));

        assertThat(existing.getAttestation()).contains(batch("set-1"));
    }

    @Test
    void attestedPublish_upgradesAPlainReportNotYetSubmitted() {
        ReportEntity existing = stored(null, Map.of("plain", "unsigned"));
        when(reportEntityRepository.findById("report-1")).thenReturn(Optional.of(existing));

        gateway.storeReportV2IfNew(stored(batch("set-2"), Map.of("frozen", "signed")));

        assertThat(existing.getAttestation()).contains(batch("set-2"));
        assertThat(existing.getReportData()).containsEntry("frozen", "signed");
    }
}
