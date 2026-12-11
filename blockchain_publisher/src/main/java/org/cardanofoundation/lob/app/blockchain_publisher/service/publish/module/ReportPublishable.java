package org.cardanofoundation.lob.app.blockchain_publisher.service.publish.module;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import lombok.RequiredArgsConstructor;

import org.springframework.data.domain.Limit;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Service;

import io.vavr.control.Either;

import org.cardanofoundation.lob.app.blockchain_common.domain.OnChainTxDetails;
import org.cardanofoundation.lob.app.blockchain_publisher.domain.core.L1Batch;
import org.cardanofoundation.lob.app.blockchain_publisher.domain.entity.reports.ReportEntity;
import org.cardanofoundation.lob.app.blockchain_publisher.repository.ReportEntityRepositoryGateway;
import org.cardanofoundation.lob.app.blockchain_publisher.service.publish.CardanoPublishable;
import org.cardanofoundation.lob.app.blockchain_publisher.service.publish.module.report.API3L1TransactionCreator;
import org.cardanofoundation.lob.app.blockchain_publisher.service.publish.report.ReportLedgerStatusAggregator;

/**
 * Publishable module for reports (API3): each report becomes its own Cardano transaction, dispatched without a
 * locking window.
 */
@Service
@RequiredArgsConstructor
public class ReportPublishable implements CardanoPublishable<ReportEntity> {

    private final ReportEntityRepositoryGateway repositoryGateway;
    private final API3L1TransactionCreator l1TransactionCreator;
    private final ReportLedgerStatusAggregator reportLedgerStatusAggregator;

    @Override
    public String type() {
        return "reports";
    }

    @Override
    public Set<ReportEntity> findReadyToDispatch(String organisationId, int batchSize) {
        return repositoryGateway.findReportsV2ByStatus(organisationId, batchSize);
    }

    @Override
    public Collection<Set<ReportEntity>> groupForDispatch(Set<ReportEntity> toDispatch) {
        // one Cardano transaction per report
        return toDispatch.stream()
                .<Set<ReportEntity>>map(Set::of)
                .toList();
    }

    @Override
    public Either<ProblemDetail, Optional<L1Batch<ReportEntity>>> buildL1Transaction(String organisationId, Set<ReportEntity> unit) {
        ReportEntity report = unit.iterator().next();

        return l1TransactionCreator.pullBlockchainTransaction(report)
                .map(api3 -> Optional.of(new L1Batch<>(
                        report.getOrganisationId(),
                        Set.of(report),
                        Set.of(),
                        api3.creationSlot(),
                        api3.serialisedTxData(),
                        api3.receiverAddress())));
    }

    @Override
    public Set<ReportEntity> findNotFinalizedYet(String organisationId, Limit limit) {
        return repositoryGateway.findDispatchedReportsV2ThatAreNotFinalizedYet(organisationId, limit);
    }

    @Override
    public void store(ReportEntity entity) {
        repositoryGateway.storeReport(entity);
    }

    @Override
    public void storeAll(Set<ReportEntity> entities) {
        entities.forEach(repositoryGateway::storeReport);
    }

    /** LOB-2526: keep the block the transaction landed in. */
    @Override
    public boolean recordsOnChainDetails() {
        return true;
    }

    @Override
    public void recordOnChainDetails(ReportEntity entity, OnChainTxDetails details) {
        Optional.ofNullable(details.getBlockHeight()).ifPresent(entity::setBlockHeight);
        Optional.ofNullable(details.getBlockTime())
                .map(seconds -> LocalDateTime.ofEpochSecond(seconds, 0, ZoneOffset.UTC))
                .ifPresent(entity::setBlockTime);
    }

    /** LOB-2526: keep the hash of an accepted transaction and never send a landed one twice. */
    @Override
    public boolean tracksSubmittedTransactions() {
        return true;
    }

    @Override
    public void notifyLedgerUpdate(String organisationId, Set<ReportEntity> entities) {
        // LOB-2526: one status per report, covering its co-signer transactions too
        reportLedgerStatusAggregator.notifyReports(organisationId,
                entities.stream().map(ReportEntity::getId).collect(Collectors.toSet()));
    }

}
