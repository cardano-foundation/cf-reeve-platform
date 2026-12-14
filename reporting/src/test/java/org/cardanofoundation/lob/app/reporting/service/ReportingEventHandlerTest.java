package org.cardanofoundation.lob.app.reporting.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.mockito.Mockito.verifyNoInteractions;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import org.cardanofoundation.lob.app.blockchain_common.domain.AttestationTransaction;
import org.cardanofoundation.lob.app.blockchain_common.domain.BlockchainReceipt;
import org.cardanofoundation.lob.app.blockchain_common.domain.LedgerDispatchStatus;
import org.cardanofoundation.lob.app.blockchain_common.domain.LedgerStatusUpdate;
import org.cardanofoundation.lob.app.blockchain_common.domain.LedgerUpdateType;
import org.cardanofoundation.lob.app.blockchain_common.domain.LedgerUpdatedEvent;
import org.cardanofoundation.lob.app.reporting.job.ReprocessJob;
import org.cardanofoundation.lob.app.reporting.model.entity.ReportAttestationTransactionEntity;
import org.cardanofoundation.lob.app.reporting.model.entity.ReportEntity;
import org.cardanofoundation.lob.app.reporting.repository.ReportAttestationTransactionRepository;
import org.cardanofoundation.lob.app.reporting.repository.ReportingRepository;

@ExtendWith(MockitoExtension.class)
class ReportingEventHandlerTest {

    @Mock
    private ReportingRepository reportingRepository;

    @Mock
    private ReprocessJob reprocessJob;

    @Mock
    private ReportAttestationTransactionRepository attestationTransactionRepository;

    @InjectMocks
    private ReportingEventHandler reportingEventHandler;

    private LedgerUpdatedEvent reportEvent(String organisationId, LedgerStatusUpdate... updates) {
        return LedgerUpdatedEvent.builder()
                .organisationId(organisationId)
                .type(LedgerUpdateType.REPORT)
                .statusUpdates(Set.of(updates))
                .build();
    }

    @Test
    void handleReportsLedgerUpdated_withValidEvent_shouldUpdateReport() {
        String reportId = "report123";
        String organisationId = "org123";

        ReportEntity reportEntity = ReportEntity.builder()
                .id(reportId)
                .organisationId(organisationId)
                .build();

        BlockchainReceipt receipt = new BlockchainReceipt("CARDANO", "hash123");

        LedgerStatusUpdate statusUpdate = new LedgerStatusUpdate(
                reportId,
                LedgerDispatchStatus.DISPATCHED,
                null,
                Set.of(receipt)
        );

        when(reportingRepository.findAllById(Set.of(reportId))).thenReturn(List.of(reportEntity));

        reportingEventHandler.handleLedgerUpdated(reportEvent(organisationId, statusUpdate));

        ArgumentCaptor<ReportEntity> captor = ArgumentCaptor.forClass(ReportEntity.class);
        verify(reportingRepository).findAllById(Set.of(reportId));
        verify(reportingRepository).save(captor.capture());

        ReportEntity savedReport = captor.getValue();
        assertEquals(LedgerDispatchStatus.DISPATCHED, savedReport.getLedgerDispatchStatus());
        assertNull(savedReport.getLedgerDispatchStatusErrorReason());
        assertEquals("hash123", savedReport.getBlockchainHash());
        assertEquals("CARDANO", savedReport.getBlockchainType());
    }

    @Test
    void handleReportsLedgerUpdated_withErrorReason_shouldSetErrorReason() {
        String reportId = "report456";
        String organisationId = "org456";
        String errorReason = "Transaction failed";

        ReportEntity reportEntity = ReportEntity.builder()
                .id(reportId)
                .organisationId(organisationId)
                .build();

        LedgerStatusUpdate statusUpdate = new LedgerStatusUpdate(
                reportId,
                LedgerDispatchStatus.FAILED,
                errorReason,
                Set.of()
        );

        when(reportingRepository.findAllById(Set.of(reportId))).thenReturn(List.of(reportEntity));

        reportingEventHandler.handleLedgerUpdated(reportEvent(organisationId, statusUpdate));

        ArgumentCaptor<ReportEntity> captor = ArgumentCaptor.forClass(ReportEntity.class);
        verify(reportingRepository).save(captor.capture());

        ReportEntity savedReport = captor.getValue();
        assertEquals(LedgerDispatchStatus.FAILED, savedReport.getLedgerDispatchStatus());
        assertEquals(errorReason, savedReport.getLedgerDispatchStatusErrorReason());
        assertNull(savedReport.getBlockchainHash());
        assertNull(savedReport.getBlockchainType());
    }

    @Test
    void handleReportsLedgerUpdated_withEmptyBlockchainReceipts_shouldNotSetBlockchainInfo() {
        String reportId = "report789";
        String organisationId = "org789";

        ReportEntity reportEntity = ReportEntity.builder()
                .id(reportId)
                .organisationId(organisationId)
                .build();

        LedgerStatusUpdate statusUpdate = new LedgerStatusUpdate(
                reportId,
                LedgerDispatchStatus.MARK_DISPATCH,
                null,
                Set.of()
        );

        when(reportingRepository.findAllById(Set.of(reportId))).thenReturn(List.of(reportEntity));

        reportingEventHandler.handleLedgerUpdated(reportEvent(organisationId, statusUpdate));

        ArgumentCaptor<ReportEntity> captor = ArgumentCaptor.forClass(ReportEntity.class);
        verify(reportingRepository).save(captor.capture());

        ReportEntity savedReport = captor.getValue();
        assertEquals(LedgerDispatchStatus.MARK_DISPATCH, savedReport.getLedgerDispatchStatus());
        assertNull(savedReport.getBlockchainHash());
        assertNull(savedReport.getBlockchainType());
    }

    @Test
    void handleReportsLedgerUpdated_withMultipleReports_shouldUpdateAll() {
        String reportId1 = "report1";
        String reportId2 = "report2";
        String organisationId = "org123";

        ReportEntity reportEntity1 = ReportEntity.builder()
                .id(reportId1)
                .organisationId(organisationId)
                .build();

        ReportEntity reportEntity2 = ReportEntity.builder()
                .id(reportId2)
                .organisationId(organisationId)
                .build();

        BlockchainReceipt receipt1 = new BlockchainReceipt("CARDANO", "hash1");
        BlockchainReceipt receipt2 = new BlockchainReceipt("CARDANO", "hash2");

        LedgerStatusUpdate statusUpdate1 = new LedgerStatusUpdate(
                reportId1,
                LedgerDispatchStatus.DISPATCHED,
                null,
                Set.of(receipt1)
        );

        LedgerStatusUpdate statusUpdate2 = new LedgerStatusUpdate(
                reportId2,
                LedgerDispatchStatus.COMPLETED,
                null,
                Set.of(receipt2)
        );

        when(reportingRepository.findAllById(Set.of(reportId1, reportId2)))
                .thenReturn(List.of(reportEntity1, reportEntity2));

        reportingEventHandler.handleLedgerUpdated(reportEvent(organisationId, statusUpdate1, statusUpdate2));

        verify(reportingRepository).findAllById(Set.of(reportId1, reportId2));
        verify(reportingRepository, times(2)).save(any(ReportEntity.class));

        assertEquals(LedgerDispatchStatus.DISPATCHED, reportEntity1.getLedgerDispatchStatus());
        assertEquals("hash1", reportEntity1.getBlockchainHash());
        assertEquals("CARDANO", reportEntity1.getBlockchainType());

        assertEquals(LedgerDispatchStatus.COMPLETED, reportEntity2.getLedgerDispatchStatus());
        assertEquals("hash2", reportEntity2.getBlockchainHash());
        assertEquals("CARDANO", reportEntity2.getBlockchainType());
    }

    @Test
    void handleReportsLedgerUpdated_withNoMatchingReports_shouldNotSaveAnything() {
        String reportId = "nonexistent";
        String organisationId = "org999";

        LedgerStatusUpdate statusUpdate = new LedgerStatusUpdate(
                reportId,
                LedgerDispatchStatus.DISPATCHED,
                null,
                Set.of()
        );

        when(reportingRepository.findAllById(Set.of(reportId))).thenReturn(List.of());

        reportingEventHandler.handleLedgerUpdated(reportEvent(organisationId, statusUpdate));

        verify(reportingRepository).findAllById(Set.of(reportId));
        verify(reportingRepository, never()).save(any(ReportEntity.class));
    }

    @Test
    void handleReportsLedgerUpdated_withRetryingStatus_shouldUpdateStatus() {
        String reportId = "report888";
        String organisationId = "org888";
        String errorReason = "Network timeout, retrying";

        ReportEntity reportEntity = ReportEntity.builder()
                .id(reportId)
                .organisationId(organisationId)
                .ledgerDispatchStatus(LedgerDispatchStatus.MARK_DISPATCH)
                .build();

        LedgerStatusUpdate statusUpdate = new LedgerStatusUpdate(
                reportId,
                LedgerDispatchStatus.RETRYING,
                errorReason,
                Set.of()
        );

        when(reportingRepository.findAllById(Set.of(reportId))).thenReturn(List.of(reportEntity));

        reportingEventHandler.handleLedgerUpdated(reportEvent(organisationId, statusUpdate));

        ArgumentCaptor<ReportEntity> captor = ArgumentCaptor.forClass(ReportEntity.class);
        verify(reportingRepository).save(captor.capture());

        ReportEntity savedReport = captor.getValue();
        assertEquals(LedgerDispatchStatus.RETRYING, savedReport.getLedgerDispatchStatus());
        assertEquals(errorReason, savedReport.getLedgerDispatchStatusErrorReason());
    }

    @Test
    void attestedReportUpdate_storesEachTransactionWithItsBlock() {
        ReportEntity reportEntity = ReportEntity.builder().id("r1").organisationId("org1").build();
        LedgerStatusUpdate statusUpdate = new LedgerStatusUpdate("r1", LedgerDispatchStatus.FINALIZED, null,
                Set.of(new BlockchainReceipt("CARDANO", "main-tx")));
        LocalDateTime blockTime = LocalDateTime.of(2026, 12, 9, 21, 57, 13);
        statusUpdate.setTransactions(Set.of(
                new AttestationTransaction("Ea", "main-tx", 44388L, blockTime, LedgerDispatchStatus.FINALIZED)));
        when(reportingRepository.findAllById(Set.of("r1"))).thenReturn(List.of(reportEntity));
        when(attestationTransactionRepository.findById(any())).thenReturn(Optional.empty());

        reportingEventHandler.handleLedgerUpdated(reportEvent("org1", statusUpdate));

        ArgumentCaptor<ReportAttestationTransactionEntity> saved = ArgumentCaptor.forClass(ReportAttestationTransactionEntity.class);
        verify(attestationTransactionRepository).save(saved.capture());
        assertEquals("r1", saved.getValue().getReportId());
        assertEquals("Ea", saved.getValue().getSignerAid());
        assertEquals("main-tx", saved.getValue().getTxHash());
        assertEquals(44388L, saved.getValue().getBlockHeight());
        assertEquals(blockTime, saved.getValue().getBlockTime());
        assertEquals(LedgerDispatchStatus.FINALIZED, saved.getValue().getStatus());
    }

    @Test
    void plainReportUpdate_storesNoTransactions() {
        ReportEntity reportEntity = ReportEntity.builder().id("r1").organisationId("org1").build();
        when(reportingRepository.findAllById(Set.of("r1"))).thenReturn(List.of(reportEntity));

        reportingEventHandler.handleLedgerUpdated(reportEvent("org1",
                new LedgerStatusUpdate("r1", LedgerDispatchStatus.DISPATCHED, null, Set.of())));

        verifyNoInteractions(attestationTransactionRepository);
    }

}
