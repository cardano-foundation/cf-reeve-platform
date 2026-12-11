package org.cardanofoundation.lob.app.blockchain_publisher.service.publish.report;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Optional;
import java.util.Set;

import org.springframework.context.ApplicationEventPublisher;

import org.mockito.ArgumentCaptor;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.cardanofoundation.lob.app.blockchain_common.domain.BlockchainReceipt;
import org.cardanofoundation.lob.app.blockchain_common.domain.FinalityScore;
import org.cardanofoundation.lob.app.blockchain_common.domain.LedgerDispatchStatus;
import org.cardanofoundation.lob.app.blockchain_common.domain.LedgerStatusUpdate;
import org.cardanofoundation.lob.app.blockchain_common.domain.LedgerUpdateType;
import org.cardanofoundation.lob.app.blockchain_common.domain.LedgerUpdatedEvent;
import org.cardanofoundation.lob.app.blockchain_publisher.domain.core.BlockchainPublishStatus;
import org.cardanofoundation.lob.app.blockchain_publisher.domain.entity.reports.ReportCoSignatureEntity;
import org.cardanofoundation.lob.app.blockchain_publisher.domain.entity.reports.ReportEntity;
import org.cardanofoundation.lob.app.blockchain_publisher.domain.entity.txs.L1SubmissionData;
import org.cardanofoundation.lob.app.blockchain_publisher.repository.ReportCoSignatureEntityRepositoryGateway;
import org.cardanofoundation.lob.app.blockchain_publisher.repository.ReportEntityRepositoryGateway;
import org.cardanofoundation.lob.app.blockchain_publisher.service.BlockchainPublishStatusMapper;

class ReportLedgerStatusAggregatorTest {

    private static final String ORG = "org-1";
    private static final String REPORT = "report-1";

    private ReportEntityRepositoryGateway reports;
    private ReportCoSignatureEntityRepositoryGateway coSignatures;
    private ApplicationEventPublisher events;
    private ReportLedgerStatusAggregator aggregator;

    @BeforeEach
    void setUp() {
        reports = mock(ReportEntityRepositoryGateway.class);
        coSignatures = mock(ReportCoSignatureEntityRepositoryGateway.class);
        events = mock(ApplicationEventPublisher.class);
        aggregator = new ReportLedgerStatusAggregator(reports, coSignatures, new BlockchainPublishStatusMapper(), events);
    }

    private static L1SubmissionData finalised(String hash) {
        return L1SubmissionData.builder().transactionHash(hash).publishStatus(BlockchainPublishStatus.FINALIZED)
                .finalityScore(FinalityScore.FINAL).build();
    }

    private void report(L1SubmissionData data, ReportCoSignatureEntity... coSigners) {
        ReportEntity report = ReportEntity.builder().id(REPORT).organisationId(ORG).l1SubmissionData(data).build();
        when(reports.findReport(ORG, REPORT)).thenReturn(Optional.of(report));
        when(coSignatures.findByReport(ORG, REPORT)).thenReturn(Set.of(coSigners));
    }

    private static ReportCoSignatureEntity coSigner(String id, L1SubmissionData data) {
        return ReportCoSignatureEntity.builder().id(id).organisationId(ORG).reportId(REPORT).aid("E" + id)
                .l1SubmissionData(data).build();
    }

    @Test
    void aFailedCoSignerTransaction_makesTheReportFailed_evenWhenTheReportTxIsFinalised() {
        report(finalised("report-tx"),
                coSigner("c1", finalised("c1-tx")),
                coSigner("c2", L1SubmissionData.builder().publishStatus(BlockchainPublishStatus.ERROR)
                        .publishStatusErrorReason("All inputs are spent").build()));

        LedgerStatusUpdate update = aggregator.statusOf(ORG, REPORT).orElseThrow();

        assertThat(update.getStatus()).isEqualTo(LedgerDispatchStatus.FAILED);
        assertThat(update.getLedgerDispatchStatusErrorReason()).isEqualTo("All inputs are spent");
        assertThat(update.getBlockchainReceipts()).extracting(BlockchainReceipt::getHash).containsExactly("report-tx");
    }

    @Test
    void theReportIsOnlyFinalisedWhenEveryTransactionIs() {
        report(finalised("report-tx"),
                coSigner("c1", L1SubmissionData.builder().transactionHash("c1-tx")
                        .publishStatus(BlockchainPublishStatus.VISIBLE_ON_CHAIN).finalityScore(FinalityScore.LOW).build()));

        assertThat(aggregator.statusOf(ORG, REPORT).orElseThrow().getStatus()).isEqualTo(LedgerDispatchStatus.DISPATCHED);
    }

    @Test
    void allTransactionsFinalised_reportIsFinalised() {
        report(finalised("report-tx"), coSigner("c1", finalised("c1-tx")));

        assertThat(aggregator.statusOf(ORG, REPORT).orElseThrow().getStatus()).isEqualTo(LedgerDispatchStatus.FINALIZED);
    }

    @Test
    void aPlainReportWithoutCoSigners_keepsItsOwnStatus() {
        report(finalised("report-tx"));

        assertThat(aggregator.statusOf(ORG, REPORT).orElseThrow().getStatus()).isEqualTo(LedgerDispatchStatus.FINALIZED);
    }

    @Test
    void notifyReports_sendsOneReportLedgerUpdate() {
        report(finalised("report-tx"));

        aggregator.notifyReports(ORG, Set.of(REPORT));

        ArgumentCaptor<LedgerUpdatedEvent> event = ArgumentCaptor.forClass(LedgerUpdatedEvent.class);
        verify(events).publishEvent(event.capture());
        assertThat(event.getValue().getType()).isEqualTo(LedgerUpdateType.REPORT);
        assertThat(event.getValue().getStatusUpdates()).hasSize(1);
    }

    @Test
    void notifyReports_unknownReport_sendsNothing() {
        when(reports.findReport(ORG, "nope")).thenReturn(Optional.empty());

        aggregator.notifyReports(ORG, Set.of("nope"));

        verify(events, never()).publishEvent(org.mockito.ArgumentMatchers.any(Object.class));
    }

}
