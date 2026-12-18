package org.cardanofoundation.lob.app.blockchain_publisher.service.publish;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;

import com.bloxbean.cardano.client.api.exception.ApiException;
import io.vavr.control.Either;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import org.cardanofoundation.lob.app.blockchain_common.domain.OnChainTxDetails;
import org.cardanofoundation.lob.app.blockchain_publisher.domain.core.BlockchainPublishStatus;
import org.cardanofoundation.lob.app.blockchain_publisher.domain.core.L1Batch;
import org.cardanofoundation.lob.app.blockchain_publisher.domain.core.L1Submission;
import org.cardanofoundation.lob.app.blockchain_publisher.domain.entity.txs.L1SubmissionData;
import org.cardanofoundation.lob.app.blockchain_publisher.domain.entity.txs.TransactionEntity;
import org.cardanofoundation.lob.app.blockchain_publisher.service.dispatch.ImmediateDispatchingStrategy;
import org.cardanofoundation.lob.app.blockchain_publisher.service.transation_submit.TransactionSubmissionService;
import org.cardanofoundation.lob.app.blockchain_reader.BlockchainReaderPublicApiIF;
import org.cardanofoundation.lob.app.organisation.OrganisationPublicApi;
import org.cardanofoundation.lob.app.organisation.domain.entity.Organisation;

@ExtendWith(MockitoExtension.class)
class CardanoDispatcherTest {

    @Mock
    private OrganisationPublicApi organisationPublicApi;
    @Mock
    private TransactionSubmissionService transactionSubmissionService;
    @Mock
    private L1SubmissionDataUpdater l1SubmissionDataUpdater;

    @Mock
    private BlockchainReaderPublicApiIF blockchainReaderPublicApi;

    @InjectMocks
    private CardanoDispatcher dispatcher;

    @Mock
    private CardanoPublishable<TransactionEntity> module;

    private static final int DEFAULT_BATCH = 50;

    private Organisation org() {
        Organisation organisation = new Organisation();
        organisation.setId("org1");
        return organisation;
    }

    @Test
    void noOrganisations() {
        when(organisationPublicApi.listAll()).thenReturn(List.of());

        dispatcher.dispatch(module);

        verify(organisationPublicApi).listAll();
        verify(module, never()).findReadyToDispatch(anyString(), anyInt());
        verifyNoInteractions(transactionSubmissionService);
    }

    @Test
    void nothingToDispatch_unlocksRemainingWhenLocking() {
        when(organisationPublicApi.listAll()).thenReturn(List.of(org()));
        when(module.findReadyToDispatch("org1", DEFAULT_BATCH)).thenReturn(Set.of());
        when(module.dispatchingStrategy()).thenReturn(new ImmediateDispatchingStrategy<>());
        when(module.supportsLocking()).thenReturn(true);

        dispatcher.dispatch(module);

        verify(module).unlock(Set.of());
        verify(module, never()).buildL1Transaction(anyString(), any());
        verifyNoInteractions(transactionSubmissionService);
    }

    @Test
    void buildProblem_appliesFailureAndNotifies() {
        TransactionEntity tx = TransactionEntity.builder().id("tx1").build();
        L1SubmissionData failureData = L1SubmissionData.builder().publishRetry(1L).publishStatus(BlockchainPublishStatus.STORED).build();

        when(organisationPublicApi.listAll()).thenReturn(List.of(org()));
        when(module.findReadyToDispatch("org1", DEFAULT_BATCH)).thenReturn(Set.of(tx));
        when(module.dispatchingStrategy()).thenReturn(new ImmediateDispatchingStrategy<>());
        when(module.groupForDispatch(Set.of(tx))).thenReturn(List.of(Set.of(tx)));
        when(module.buildL1Transaction("org1", Set.of(tx)))
                .thenReturn(Either.left(ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR, "boom")));
        when(l1SubmissionDataUpdater.applyFailure(any(), eq("boom"))).thenReturn(failureData);

        dispatcher.dispatch(module);

        verify(l1SubmissionDataUpdater).applyFailure(any(), eq("boom"));
        verify(module).store(tx);
        verify(module).notifyLedgerUpdate("org1", Set.of(tx));
        verifyNoInteractions(transactionSubmissionService);
    }

    @Test
    void buildEmpty_appliesFailureAndNotifies() {
        TransactionEntity tx = TransactionEntity.builder().id("tx1").build();
        L1SubmissionData failureData = L1SubmissionData.builder().publishRetry(1L).build();

        when(organisationPublicApi.listAll()).thenReturn(List.of(org()));
        when(module.findReadyToDispatch("org1", DEFAULT_BATCH)).thenReturn(Set.of(tx));
        when(module.dispatchingStrategy()).thenReturn(new ImmediateDispatchingStrategy<>());
        when(module.groupForDispatch(Set.of(tx))).thenReturn(List.of(Set.of(tx)));
        when(module.buildL1Transaction("org1", Set.of(tx))).thenReturn(Either.right(Optional.empty()));
        when(l1SubmissionDataUpdater.applyFailure(any(), eq("Empty response"))).thenReturn(failureData);

        dispatcher.dispatch(module);

        verify(l1SubmissionDataUpdater).applyFailure(any(), eq("Empty response"));
        verify(module).store(tx);
        verify(module).notifyLedgerUpdate("org1", Set.of(tx));
        verifyNoInteractions(transactionSubmissionService);
    }

    @Test
    void success_setsSubmittedStoresAndNotifies() throws ApiException {
        TransactionEntity tx = TransactionEntity.builder().id("tx1").build();
        byte[] data = new byte[]{1, 2, 3};
        L1Batch<TransactionEntity> batch = new L1Batch<>("org1", Set.of(tx), Set.of(), 42L, data, "receiver");

        when(organisationPublicApi.listAll()).thenReturn(List.of(org()));
        when(module.findReadyToDispatch("org1", DEFAULT_BATCH)).thenReturn(Set.of(tx));
        when(module.dispatchingStrategy()).thenReturn(new ImmediateDispatchingStrategy<>());
        when(module.groupForDispatch(Set.of(tx))).thenReturn(List.of(Set.of(tx)));
        when(module.buildL1Transaction("org1", Set.of(tx))).thenReturn(Either.right(Optional.of(batch)));
        when(module.supportsLocking()).thenReturn(true);
        when(transactionSubmissionService.submitTransactionWithPossibleConfirmation(data, "receiver"))
                .thenReturn(new L1Submission("hash1", Optional.of(7L), true));

        dispatcher.dispatch(module);

        verify(module).lock(Set.of(tx));
        verify(module).store(tx);
        verify(module).notifyLedgerUpdate("org1", Set.of(tx));
        verify(module).unlock(Set.of(tx));

        L1SubmissionData submissionData = tx.getL1SubmissionData().orElseThrow();
        assertEquals(Optional.of(BlockchainPublishStatus.SUBMITTED), submissionData.getPublishStatus());
        assertEquals(Optional.of("hash1"), submissionData.getTransactionHash());
        assertEquals(Optional.of(7L), submissionData.getAbsoluteSlot());
        assertEquals(Optional.of(42L), submissionData.getCreationSlot());
    }

    @Test
    void submissionException_appliesFailure() throws ApiException {
        TransactionEntity tx = TransactionEntity.builder().id("tx1").build();
        byte[] data = new byte[]{1};
        L1Batch<TransactionEntity> batch = new L1Batch<>("org1", Set.of(tx), Set.of(), 42L, data, "receiver");
        L1SubmissionData failureData = L1SubmissionData.builder().publishRetry(1L).build();

        when(organisationPublicApi.listAll()).thenReturn(List.of(org()));
        when(module.findReadyToDispatch("org1", DEFAULT_BATCH)).thenReturn(Set.of(tx));
        when(module.dispatchingStrategy()).thenReturn(new ImmediateDispatchingStrategy<>());
        when(module.groupForDispatch(Set.of(tx))).thenReturn(List.of(Set.of(tx)));
        when(module.buildL1Transaction("org1", Set.of(tx))).thenReturn(Either.right(Optional.of(batch)));
        when(transactionSubmissionService.submitTransactionWithPossibleConfirmation(data, "receiver")).thenThrow(new ApiException("submit failed"));
        lenient().when(l1SubmissionDataUpdater.applyFailure(any(), anyString())).thenReturn(failureData);

        dispatcher.dispatch(module);

        verify(l1SubmissionDataUpdater).applyFailure(any(), any());
        verify(module).store(tx);
        verify(module).notifyLedgerUpdate("org1", Set.of(tx));
    }


    // --- LOB-2526: modules that track submitted transactions (reports, co-signatures) ---------------------------

    private L1Batch<TransactionEntity> trackedBatch(TransactionEntity tx) {
        L1Batch<TransactionEntity> batch = new L1Batch<>("org1", Set.of(tx), Set.of(), 42L, new byte[]{1, 2, 3}, "receiver");
        when(organisationPublicApi.listAll()).thenReturn(List.of(org()));
        when(module.findReadyToDispatch("org1", DEFAULT_BATCH)).thenReturn(Set.of(tx));
        when(module.dispatchingStrategy()).thenReturn(new ImmediateDispatchingStrategy<>());
        when(module.groupForDispatch(Set.of(tx))).thenReturn(List.of(Set.of(tx)));
        when(module.tracksSubmittedTransactions()).thenReturn(true);
        return batch;
    }

    @Test
    void tracked_confirmationFails_keepsTheAcceptedTxAsSubmitted() throws ApiException {
        TransactionEntity tx = TransactionEntity.builder().id("tx1").build();
        L1Batch<TransactionEntity> batch = trackedBatch(tx);
        when(module.buildL1Transaction("org1", Set.of(tx))).thenReturn(Either.right(Optional.of(batch)));
        when(transactionSubmissionService.submitTransaction(batch.serialisedTxData())).thenReturn("hash-1");
        when(transactionSubmissionService.awaitConfirmation("hash-1", "receiver"))
                .thenThrow(new IllegalStateException("node went down"));

        dispatcher.dispatch(module);

        L1SubmissionData data = tx.getL1SubmissionData().orElseThrow();
        assertThat(data.getTransactionHash()).contains("hash-1");
        assertThat(data.getCreationSlot()).contains(42L);
        assertThat(data.getPublishStatus()).contains(BlockchainPublishStatus.SUBMITTED);
        verify(l1SubmissionDataUpdater, never()).applyFailure(any(), any());
    }

    @Test
    void tracked_confirmed_storesTheSlot() throws ApiException {
        TransactionEntity tx = TransactionEntity.builder().id("tx1").build();
        L1Batch<TransactionEntity> batch = trackedBatch(tx);
        when(module.buildL1Transaction("org1", Set.of(tx))).thenReturn(Either.right(Optional.of(batch)));
        when(transactionSubmissionService.submitTransaction(batch.serialisedTxData())).thenReturn("hash-1");
        when(transactionSubmissionService.awaitConfirmation("hash-1", "receiver"))
                .thenReturn(new L1Submission("hash-1", Optional.of(500L), true));

        dispatcher.dispatch(module);

        assertThat(tx.getL1SubmissionData().orElseThrow().getAbsoluteSlot()).contains(500L);
        verify(transactionSubmissionService, never()).submitTransactionWithPossibleConfirmation(any(), any());
    }

    @Test
    void tracked_rejectedAndNotOnChain_countsAsAFailure() {
        TransactionEntity tx = TransactionEntity.builder().id("tx1").build();
        L1Batch<TransactionEntity> batch = trackedBatch(tx);
        when(module.buildL1Transaction("org1", Set.of(tx))).thenReturn(Either.right(Optional.of(batch)));
        when(transactionSubmissionService.submitTransaction(batch.serialisedTxData()))
                .thenThrow(new IllegalStateException("All inputs are spent"));
        when(l1SubmissionDataUpdater.applyFailure(any(), any()))
                .thenReturn(L1SubmissionData.builder().publishRetry(1L).publishStatus(BlockchainPublishStatus.STORED).build());

        dispatcher.dispatch(module);

        verify(l1SubmissionDataUpdater).applyFailure(any(), eq("All inputs are spent"));
        assertThat(tx.getL1SubmissionData().orElseThrow().getTransactionHash()).isEmpty();
    }

    @Test
    void tracked_rowWithAHashAlreadyOnChain_isNotSentAgain() {
        TransactionEntity tx = TransactionEntity.builder().id("tx1").build();
        tx.setL1SubmissionData(Optional.of(L1SubmissionData.builder()
                .transactionHash("landed").creationSlot(7L).publishStatus(BlockchainPublishStatus.STORED).build()));
        trackedBatch(tx);
        when(blockchainReaderPublicApi.getTxDetails("landed")).thenReturn(Either.right(Optional.of(new OnChainTxDetails())));

        dispatcher.dispatch(module);

        assertThat(tx.getL1SubmissionData().orElseThrow().getPublishStatus()).contains(BlockchainPublishStatus.SUBMITTED);
        assertThat(tx.getL1SubmissionData().orElseThrow().getTransactionHash()).contains("landed");
        verify(module, never()).buildL1Transaction(anyString(), any());
        verifyNoInteractions(transactionSubmissionService);
        verify(module).notifyLedgerUpdate("org1", Set.of(tx));
    }

    @Test
    void tracked_rowWithAHashNotOnChain_isSentAgain() throws ApiException {
        TransactionEntity tx = TransactionEntity.builder().id("tx1").build();
        tx.setL1SubmissionData(Optional.of(L1SubmissionData.builder()
                .transactionHash("lost").creationSlot(7L).publishStatus(BlockchainPublishStatus.STORED).build()));
        L1Batch<TransactionEntity> batch = trackedBatch(tx);
        when(blockchainReaderPublicApi.getTxDetails("lost")).thenReturn(Either.right(Optional.empty()));
        when(module.buildL1Transaction("org1", Set.of(tx))).thenReturn(Either.right(Optional.of(batch)));
        when(transactionSubmissionService.submitTransaction(batch.serialisedTxData())).thenReturn("hash-2");
        when(transactionSubmissionService.awaitConfirmation("hash-2", "receiver"))
                .thenReturn(new L1Submission("hash-2", Optional.empty(), false));

        dispatcher.dispatch(module);

        assertThat(tx.getL1SubmissionData().orElseThrow().getTransactionHash()).contains("hash-2");
    }

    @Test
    void tracked_chainLookupFails_rowIsNotSentAgainThisRun() {
        // Fail closed: if the chain can't say whether the earlier tx landed, a new one could publish the
        // same signed data twice.
        TransactionEntity tx = TransactionEntity.builder().id("tx1").build();
        tx.setL1SubmissionData(Optional.of(L1SubmissionData.builder()
                .transactionHash("unknown").creationSlot(7L).publishStatus(BlockchainPublishStatus.STORED).build()));
        trackedBatch(tx);
        ProblemDetail readerDown = ProblemDetail.forStatus(503);
        readerDown.setDetail("indexer unavailable");
        when(blockchainReaderPublicApi.getTxDetails("unknown")).thenReturn(Either.left(readerDown));

        dispatcher.dispatch(module);

        verify(module, never()).buildL1Transaction(anyString(), any());
        verifyNoInteractions(transactionSubmissionService);
        verify(l1SubmissionDataUpdater, never()).applyFailure(any(), any());
        assertThat(tx.getL1SubmissionData().orElseThrow().getTransactionHash()).contains("unknown");
        assertThat(tx.getL1SubmissionData().orElseThrow().getPublishStatus()).contains(BlockchainPublishStatus.STORED);
    }

    @Test
    void tracked_chainLookupThrows_rowIsNotSentAgainThisRun() {
        TransactionEntity tx = TransactionEntity.builder().id("tx1").build();
        tx.setL1SubmissionData(Optional.of(L1SubmissionData.builder()
                .transactionHash("unknown").creationSlot(7L).publishStatus(BlockchainPublishStatus.STORED).build()));
        trackedBatch(tx);
        when(blockchainReaderPublicApi.getTxDetails("unknown")).thenThrow(new IllegalStateException("connection refused"));

        dispatcher.dispatch(module);

        verify(module, never()).buildL1Transaction(anyString(), any());
        verifyNoInteractions(transactionSubmissionService);
        verify(l1SubmissionDataUpdater, never()).applyFailure(any(), any());
    }

}
