package org.cardanofoundation.lob.app.blockchain_publisher.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import org.cardanofoundation.lob.app.accounting_reporting_core.domain.event.ledger.TransactionStatusRequestEvent;
import org.cardanofoundation.lob.app.blockchain_common.domain.LedgerUpdateType;
import org.cardanofoundation.lob.app.blockchain_common.domain.events.AttestedPublishBatch;
import org.cardanofoundation.lob.app.blockchain_publisher.domain.core.BlockchainPublishStatus;
import org.cardanofoundation.lob.app.blockchain_publisher.domain.entity.reports.ReportCoSignatureEntity;
import org.cardanofoundation.lob.app.blockchain_publisher.domain.entity.reports.ReportEntity;
import org.cardanofoundation.lob.app.blockchain_publisher.domain.entity.txs.L1SubmissionData;
import org.cardanofoundation.lob.app.blockchain_publisher.domain.entity.txs.Organisation;
import org.cardanofoundation.lob.app.blockchain_publisher.domain.entity.txs.TransactionEntity;
import org.cardanofoundation.lob.app.blockchain_publisher.repository.ReportCoSignatureEntityRepositoryGateway;
import org.cardanofoundation.lob.app.blockchain_publisher.repository.ReportEntityRepositoryGateway;
import org.cardanofoundation.lob.app.blockchain_publisher.repository.TransactionEntityRepositoryGateway;
import org.cardanofoundation.lob.app.blockchain_publisher.service.converter.ReportConverter;
import org.cardanofoundation.lob.app.blockchain_publisher.service.converter.TransactionConverter;
import org.cardanofoundation.lob.app.blockchain_publisher.service.event_publish.LedgerUpdatedEventPublisher;
import org.cardanofoundation.lob.app.blockchain_publisher.service.publish.report.ReportLedgerStatusAggregator;
import org.cardanofoundation.lob.app.reporting.dto.events.PublishReportEvent;
import org.cardanofoundation.lob.app.reporting.dto.events.RetryReportBroadcastEvent;

@ExtendWith(MockitoExtension.class)
public class BlockchainPublisherServiceTest {

    @Mock
    private TransactionEntityRepositoryGateway transactionEntityRepositoryGateway;
    @Mock
    private ReportEntityRepositoryGateway reportEntityRepositoryGateway;
    @Mock
    private LedgerUpdatedEventPublisher ledgerUpdatedEventPublisher;
    @Mock
    private TransactionConverter transactionConverter;
    @Mock
    private ReportConverter reportConverter;
    @Mock
    private ReportCoSignatureEntityRepositoryGateway reportCoSignatureEntityRepositoryGateway;
    @Mock
    private ReportLedgerStatusAggregator reportLedgerStatusAggregator;

    @InjectMocks
    private BlockchainPublisherService blockchainPublisherService;

    @Test
    void handleTxStatusRequest() {
        TransactionStatusRequestEvent event = new TransactionStatusRequestEvent(Map.of("org1", List.of("tx1")));

        when(transactionEntityRepositoryGateway.findAllById(Set.of("tx1"))).thenReturn(List.of(
                TransactionEntity.builder().organisation(Organisation.builder().id("org1").build()).id("tx1").build()
        ));

        blockchainPublisherService.handleTxStatusRequest(event);

        verify(ledgerUpdatedEventPublisher).send("org1", LedgerUpdateType.TRANSACTION, Set.of(TransactionEntity.builder().organisation(Organisation.builder().id("org1").build()).id("tx1").build()));
    }


    private static AttestedPublishBatch batch(List<AttestedPublishBatch.CoSignature> coSignatures) {
        return new AttestedPublishBatch("set-1", 0, 1, "Eroot", List.of(), "1447", "a0", "Ecreator", "Esaid-1", "1",
                coSignatures);
    }

    @Test
    void attestedReport_withCoSigners_queuesOneCoSignatureTransactionPerCoSigner() {
        PublishReportEvent event = new PublishReportEvent();
        ReportEntity report = ReportEntity.builder().id("report-1").organisationId("org-1")
                .attestation(batch(List.of(new AttestedPublishBatch.CoSignature("Ecosigner1", "Esaid-2", "2"),
                        new AttestedPublishBatch.CoSignature("Ecosigner2", "Esaid-3", "3"))))
                .build();
        when(reportConverter.convertToDbDetached(event)).thenReturn(report);

        blockchainPublisherService.storeReportsForDispatchLater(event);

        verify(reportEntityRepositoryGateway).storeReportV2IfNew(report);
        ArgumentCaptor<ReportCoSignatureEntity> queued = ArgumentCaptor.forClass(ReportCoSignatureEntity.class);
        verify(reportCoSignatureEntityRepositoryGateway, times(2)).storeIfAbsent(queued.capture());
        assertThat(queued.getAllValues()).extracting(ReportCoSignatureEntity::getAid).containsExactly("Ecosigner1", "Ecosigner2");
        assertThat(queued.getAllValues()).allSatisfy(copy -> {
            assertThat(copy.getReportId()).isEqualTo("report-1");
            assertThat(copy.getOrganisationId()).isEqualTo("org-1");
            assertThat(copy.getAttestation().aid()).isEqualTo(copy.getAid());
            assertThat(copy.getAttestation().metadataCborHex()).isEqualTo("a0");
        });
    }

    @Test
    void singleSignerOrPlainReport_queuesNoCoSignatureTransaction() {
        PublishReportEvent single = new PublishReportEvent();
        PublishReportEvent plain = new PublishReportEvent();
        when(reportConverter.convertToDbDetached(single)).thenReturn(
                ReportEntity.builder().id("r-1").organisationId("org-1").attestation(batch(List.of())).build());
        when(reportConverter.convertToDbDetached(plain)).thenReturn(
                ReportEntity.builder().id("r-2").organisationId("org-1").build());

        blockchainPublisherService.storeReportsForDispatchLater(single);
        blockchainPublisherService.storeReportsForDispatchLater(plain);

        verify(reportCoSignatureEntityRepositoryGateway, never()).storeIfAbsent(any());
    }

    // --- LOB-2526 Retry Broadcast ---

    private static L1SubmissionData data(BlockchainPublishStatus status, String hash) {
        return L1SubmissionData.builder().publishStatus(status).transactionHash(hash).publishRetry(6L)
                .publishStatusErrorReason(status == BlockchainPublishStatus.ERROR ? "All inputs are spent" : null).build();
    }

    @Test
    void retryReportBroadcast_resetsOnlyTheFailedTransactions() {
        ReportEntity report = ReportEntity.builder().id("r1").organisationId("org1")
                .l1SubmissionData(data(BlockchainPublishStatus.ERROR, null)).build();
        ReportCoSignatureEntity landed = ReportCoSignatureEntity.builder().id("c1").organisationId("org1").reportId("r1")
                .aid("Ea").l1SubmissionData(data(BlockchainPublishStatus.SUBMITTED, "landed-tx")).build();
        ReportCoSignatureEntity failed = ReportCoSignatureEntity.builder().id("c2").organisationId("org1").reportId("r1")
                .aid("Eb").l1SubmissionData(data(BlockchainPublishStatus.ERROR, null)).build();
        when(reportEntityRepositoryGateway.findReport("org1", "r1")).thenReturn(Optional.of(report));
        when(reportCoSignatureEntityRepositoryGateway.findByReport("org1", "r1")).thenReturn(Set.of(landed, failed));

        int reset = blockchainPublisherService.retryReportBroadcast(new RetryReportBroadcastEvent("org1", "r1", "alice"));

        assertThat(reset).isEqualTo(2);
        for (L1SubmissionData resetData : List.of(report.getL1SubmissionData().orElseThrow(),
                failed.getL1SubmissionData().orElseThrow())) {
            assertThat(resetData.getPublishStatus()).contains(BlockchainPublishStatus.STORED);
            assertThat(resetData.getPublishRetry()).isZero();
            assertThat(resetData.getPublishStatusErrorReason()).isEmpty();
        }
        assertThat(landed.getL1SubmissionData().orElseThrow().getPublishStatus()).contains(BlockchainPublishStatus.SUBMITTED);
        assertThat(landed.getL1SubmissionData().orElseThrow().getTransactionHash()).contains("landed-tx");
        verify(reportCoSignatureEntityRepositoryGateway, never()).store(landed);
        verify(reportLedgerStatusAggregator).notifyReports("org1", Set.of("r1"));
    }

    @Test
    void retryReportBroadcast_nothingFailed_changesNothing() {
        ReportEntity report = ReportEntity.builder().id("r1").organisationId("org1")
                .l1SubmissionData(data(BlockchainPublishStatus.FINALIZED, "tx")).build();
        when(reportEntityRepositoryGateway.findReport("org1", "r1")).thenReturn(Optional.of(report));
        when(reportCoSignatureEntityRepositoryGateway.findByReport("org1", "r1")).thenReturn(Set.of());

        assertThat(blockchainPublisherService.retryReportBroadcast(new RetryReportBroadcastEvent("org1", "r1", "alice"))).isZero();
        verify(reportEntityRepositoryGateway, never()).storeReport(any());
        verify(reportLedgerStatusAggregator, never()).notifyReports(any(), any());
    }

}
