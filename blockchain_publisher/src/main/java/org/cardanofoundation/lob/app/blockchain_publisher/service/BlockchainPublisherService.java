package org.cardanofoundation.lob.app.blockchain_publisher.service;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import org.cardanofoundation.lob.app.accounting_reporting_core.domain.core.Transaction;
import org.cardanofoundation.lob.app.accounting_reporting_core.domain.event.ledger.TransactionStatusRequestEvent;
import org.cardanofoundation.lob.app.blockchain_common.domain.LedgerUpdateType;
import org.cardanofoundation.lob.app.blockchain_common.domain.events.AuthBeginPublishCommand;
import org.cardanofoundation.lob.app.blockchain_common.domain.events.DocumentPublishCommand;
import org.cardanofoundation.lob.app.blockchain_publisher.domain.core.BlockchainPublishStatus;
import org.cardanofoundation.lob.app.blockchain_publisher.domain.entity.authbegin.AuthBeginEntity;
import org.cardanofoundation.lob.app.blockchain_publisher.domain.entity.documents.DocumentEntity;
import org.cardanofoundation.lob.app.blockchain_publisher.domain.entity.reports.ReportCoSignatureEntity;
import org.cardanofoundation.lob.app.blockchain_publisher.domain.entity.reports.ReportEntity;
import org.cardanofoundation.lob.app.blockchain_publisher.domain.entity.spending.SpendingEventEntity;
import org.cardanofoundation.lob.app.blockchain_publisher.domain.entity.txs.L1SubmissionData;
import org.cardanofoundation.lob.app.blockchain_publisher.domain.entity.txs.TransactionEntity;
import org.cardanofoundation.lob.app.blockchain_publisher.domain.publish.PublishableEntity;
import org.cardanofoundation.lob.app.blockchain_publisher.repository.AuthBeginEntityRepositoryGateway;
import org.cardanofoundation.lob.app.blockchain_publisher.repository.DocumentEntityRepositoryGateway;
import org.cardanofoundation.lob.app.blockchain_publisher.repository.ReportCoSignatureEntityRepositoryGateway;
import org.cardanofoundation.lob.app.blockchain_publisher.repository.ReportEntityRepositoryGateway;
import org.cardanofoundation.lob.app.blockchain_publisher.repository.SpendingEventEntityRepositoryGateway;
import org.cardanofoundation.lob.app.blockchain_publisher.repository.TransactionEntityRepositoryGateway;
import org.cardanofoundation.lob.app.blockchain_publisher.service.converter.ReportConverter;
import org.cardanofoundation.lob.app.blockchain_publisher.service.converter.SpendingEventConverter;
import org.cardanofoundation.lob.app.blockchain_publisher.service.converter.TransactionConverter;
import org.cardanofoundation.lob.app.blockchain_publisher.service.event_publish.LedgerUpdatedEventPublisher;
import org.cardanofoundation.lob.app.blockchain_publisher.service.publish.module.document.DocumentConverter;
import org.cardanofoundation.lob.app.blockchain_publisher.service.publish.report.ReportLedgerStatusAggregator;
import org.cardanofoundation.lob.app.funding.domain.events.SpendingEventsPublishCommand;
import org.cardanofoundation.lob.app.reporting.dto.events.PublishReportEvent;
import org.cardanofoundation.lob.app.reporting.dto.events.RetryReportBroadcastEvent;

@Service("blockchain_publisher.blockchainPublisherService")
@RequiredArgsConstructor
@Slf4j
public class BlockchainPublisherService {

    private final TransactionEntityRepositoryGateway transactionEntityRepositoryGateway;
    private final ReportEntityRepositoryGateway reportEntityRepositoryGateway;
    private final ReportCoSignatureEntityRepositoryGateway reportCoSignatureEntityRepositoryGateway;
    private final ReportLedgerStatusAggregator reportLedgerStatusAggregator;
    private final SpendingEventEntityRepositoryGateway spendingEventEntityRepositoryGateway;
    private final DocumentEntityRepositoryGateway documentEntityRepositoryGateway;
    private final AuthBeginEntityRepositoryGateway authBeginEntityRepositoryGateway;
    private final LedgerUpdatedEventPublisher ledgerUpdatedEventPublisher;
    private final TransactionConverter transactionConverter;
    private final SpendingEventConverter spendingEventConverter;
    private final ReportConverter reportConverter;
    private final DocumentConverter documentConverter;

    @Transactional
    public void storeTransactionForDispatchLater(String organisationId,
                                                 Set<Transaction> txs) {
        log.info("dispatchTransactionsToBlockchains..., orgId:{}", organisationId);

        Set<TransactionEntity> txEntities = txs.stream()
                .map(transactionConverter::convertToDbDetached)
                .collect(Collectors.toSet());

        Set<TransactionEntity> storedTransactions = transactionEntityRepositoryGateway.storeOnlyNew(txEntities);

        Set<TransactionEntity> rollbackTransaction = transactionEntityRepositoryGateway.updateErrorRollbackTransactions(txEntities);

        ledgerUpdatedEventPublisher.send(organisationId, LedgerUpdateType.TRANSACTION, storedTransactions);
        ledgerUpdatedEventPublisher.send(organisationId, LedgerUpdateType.TRANSACTION, rollbackTransaction);
    }


    @Transactional
    public void storeReportsForDispatchLater(PublishReportEvent event) {
        ReportEntity reportEntity = reportConverter.convertToDbDetached(event);
        reportEntityRepositoryGateway.storeReportV2IfNew(reportEntity);

        // Multi-signature (LOB-2461): one extra transaction per co-signer, same frozen bytes, their 170.
        reportEntity.getAttestation().ifPresent(batch -> batch.coSignatures().forEach(coSigner ->
                reportCoSignatureEntityRepositoryGateway.storeIfAbsent(ReportCoSignatureEntity.of(
                        reportEntity.getOrganisationId(), reportEntity.getId(), batch, coSigner))));
    }

    /**
     * LOB-2526 Retry Broadcast: the report's transactions that ended in ERROR (the report itself and any co-signer)
     * go back to STORED, so the dispatcher sends the same signed data again. Transactions that were sent or are
     * on-chain are never touched, and the report itself isn't changed.
     *
     * @return how many transactions were reset
     */
    @Transactional
    public int retryReportBroadcast(RetryReportBroadcastEvent event) {
        String organisationId = event.getOrganisationId();
        String reportId = event.getReportId();
        int reset = 0;

        Optional<ReportEntity> report = reportEntityRepositoryGateway.findReport(organisationId, reportId);
        if (report.isPresent() && inError(report.get())) {
            report.get().setL1SubmissionData(Optional.of(readyToResend(report.get().getL1SubmissionData())));
            reportEntityRepositoryGateway.storeReport(report.get());
            reset++;
        }
        for (ReportCoSignatureEntity coSignature : reportCoSignatureEntityRepositoryGateway.findByReport(organisationId, reportId)) {
            if (inError(coSignature)) {
                coSignature.setL1SubmissionData(Optional.of(readyToResend(coSignature.getL1SubmissionData())));
                reportCoSignatureEntityRepositoryGateway.store(coSignature);
                reset++;
            }
        }

        log.info("Retry broadcast of report {} requested by {}: {} transaction(s) reset to STORED", reportId,
                event.getRequestedBy(), reset);
        if (reset > 0) {
            reportLedgerStatusAggregator.notifyReports(organisationId, Set.of(reportId));
        }

        return reset;
    }

    private static boolean inError(PublishableEntity entity) {
        return entity.getL1SubmissionData()
                .flatMap(L1SubmissionData::getPublishStatus)
                .filter(BlockchainPublishStatus.ERROR::equals)
                .isPresent();
    }

    /** Keeps a known hash, so the dispatcher can check the chain before sending again. */
    private static L1SubmissionData readyToResend(Optional<L1SubmissionData> previous) {
        return L1SubmissionData.builder()
                .transactionHash(previous.flatMap(L1SubmissionData::getTransactionHash).orElse(null))
                .creationSlot(previous.flatMap(L1SubmissionData::getCreationSlot).orElse(null))
                .publishStatus(BlockchainPublishStatus.STORED)
                .publishRetry(0L)
                .build();
    }

    public void handleTxStatusRequest(TransactionStatusRequestEvent event) {
        log.info("Handling TransactionStatusRequestEvent for {} transactions", event.getOrganisationTransactionIdMap().values().stream().mapToInt(List::size).sum());
        Set<String> txIds = event.getOrganisationTransactionIdMap().values().stream().flatMap(List::stream).collect(Collectors.toSet());
        List<TransactionEntity> transactionEntities = transactionEntityRepositoryGateway.findAllById(txIds);
        Map<String, Set<TransactionEntity>> organisationIdTransactionEntityMap = transactionEntities.stream().collect(Collectors.groupingBy(
                o -> o.getOrganisation().getId(),
                Collectors.mapping(Function.identity(), Collectors.toSet())
        ));
        organisationIdTransactionEntityMap.forEach((orgId, entities) ->
                ledgerUpdatedEventPublisher.send(orgId, LedgerUpdateType.TRANSACTION, entities));
    }

    @Transactional
    public void storeEventsForDispatchLater(SpendingEventsPublishCommand spendingEventsPublishCommand) {
        String organisationId = spendingEventsPublishCommand.getOrganisationId();
        log.info("storeEventsForDispatchLater..., orgId:{}, events:{}", organisationId, spendingEventsPublishCommand.getSpendingEvents().size());

        Set<SpendingEventEntity> eventEntities = spendingEventsPublishCommand.getSpendingEvents().stream()
                .map(view -> spendingEventConverter.convertToDbDetached(organisationId, view))
                .collect(Collectors.toSet());

        spendingEventEntityRepositoryGateway.storeOnlyNew(eventEntities);
    }

    @Transactional
    public void storeDocumentForDispatchLater(DocumentPublishCommand command) {
        log.info("storeDocumentForDispatchLater..., orgId:{}, documentId:{}", command.organisationId(), command.documentId());

        DocumentEntity documentEntity = documentConverter.convertToDbDetached(command);

        documentEntityRepositoryGateway.storeOnlyNew(Set.of(documentEntity));
    }

    @Transactional
    public void storeAuthBeginForDispatchLater(AuthBeginPublishCommand command) {
        log.info("storeAuthBeginForDispatchLater..., orgId:{}, ceremonyId:{}", command.organisationId(), command.ceremonyId());

        AuthBeginEntity entity = AuthBeginEntity.builder()
                .id(command.ceremonyId())
                .organisationId(command.organisationId())
                .aid(command.aid())
                .leafSchemaSaid(command.leafSchemaSaid())
                .reducedCesrChain(command.reducedCesrChain())
                .authorizedLabels(AuthBeginEntity.encodeAuthorizedLabels(command.authorizedLabels()))
                .build();
        entity.setL1SubmissionData(Optional.of(L1SubmissionData.builder()
                .publishStatus(BlockchainPublishStatus.STORED)
                .build()));

        authBeginEntityRepositoryGateway.storeIfAbsent(entity);
    }
}
