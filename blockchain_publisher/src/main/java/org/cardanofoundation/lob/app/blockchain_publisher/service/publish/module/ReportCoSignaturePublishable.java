package org.cardanofoundation.lob.app.blockchain_publisher.service.publish.module;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.data.domain.Limit;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Service;

import io.vavr.control.Either;

import org.cardanofoundation.lob.app.blockchain_common.domain.OnChainTxDetails;
import org.cardanofoundation.lob.app.blockchain_publisher.domain.core.L1Batch;
import org.cardanofoundation.lob.app.blockchain_publisher.domain.entity.reports.ReportCoSignatureEntity;
import org.cardanofoundation.lob.app.blockchain_publisher.repository.ReportCoSignatureEntityRepositoryGateway;
import org.cardanofoundation.lob.app.blockchain_publisher.service.publish.CardanoPublishable;
import org.cardanofoundation.lob.app.blockchain_publisher.service.publish.module.report.API3L1TransactionCreator;
import org.cardanofoundation.lob.app.blockchain_publisher.service.publish.report.ReportLedgerStatusAggregator;

/**
 * Publishable module for the co-signer transactions of a multi-signature attested report (LOB-2461):
 * one Cardano transaction per co-signer, with the report's frozen label-1447 bytes and that co-signer's
 * label-170 {@code ATTEST}. Built and checked by the same code as the report transaction itself
 * ({@link API3L1TransactionCreator#pullAttestedBlockchainTransaction}).
 *
 * <p>Sends no ledger update: the report's own status follows the report transaction
 * ({@link ReportPublishable}); these transactions only add attestations to it on-chain.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ReportCoSignaturePublishable implements CardanoPublishable<ReportCoSignatureEntity> {

    private final ReportCoSignatureEntityRepositoryGateway repositoryGateway;
    private final API3L1TransactionCreator l1TransactionCreator;
    private final ReportLedgerStatusAggregator reportLedgerStatusAggregator;

    @Override
    public String type() {
        return "report_cosignatures";
    }

    @Override
    public Set<ReportCoSignatureEntity> findReadyToDispatch(String organisationId, int batchSize) {
        return repositoryGateway.findReadyToBeDispatched(organisationId, batchSize);
    }

    @Override
    public Collection<Set<ReportCoSignatureEntity>> groupForDispatch(Set<ReportCoSignatureEntity> toDispatch) {
        // one Cardano transaction per co-signer: label 170 holds one ATTEST per transaction
        return toDispatch.stream()
                .<Set<ReportCoSignatureEntity>>map(Set::of)
                .toList();
    }

    @Override
    public Either<ProblemDetail, Optional<L1Batch<ReportCoSignatureEntity>>> buildL1Transaction(
            String organisationId, Set<ReportCoSignatureEntity> unit) {
        ReportCoSignatureEntity coSignature = unit.iterator().next();

        return l1TransactionCreator.pullAttestedBlockchainTransaction(coSignature.getReportId(), coSignature.getAttestation())
                .map(tx -> Optional.of(new L1Batch<>(
                        coSignature.getOrganisationId(),
                        Set.of(coSignature),
                        Set.of(),
                        tx.creationSlot(),
                        tx.serialisedTxData(),
                        tx.receiverAddress())));
    }

    @Override
    public Set<ReportCoSignatureEntity> findNotFinalizedYet(String organisationId, Limit limit) {
        return repositoryGateway.findDispatchedThatAreNotFinalizedYet(organisationId, limit);
    }

    @Override
    public void store(ReportCoSignatureEntity entity) {
        repositoryGateway.store(entity);
    }

    @Override
    public void storeAll(Set<ReportCoSignatureEntity> entities) {
        repositoryGateway.storeAll(entities);
    }

    @Override
    public boolean supportsLocking() {
        return true;
    }

    @Override
    public void lock(Set<ReportCoSignatureEntity> entities) {
        repositoryGateway.lock(entities);
    }

    @Override
    public void unlock(Set<ReportCoSignatureEntity> entities) {
        repositoryGateway.unlock(entities);
    }

    /** LOB-2526: keep the block the transaction landed in. */
    @Override
    public boolean recordsOnChainDetails() {
        return true;
    }

    @Override
    public void recordOnChainDetails(ReportCoSignatureEntity entity, OnChainTxDetails details) {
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
    public void notifyLedgerUpdate(String organisationId, Set<ReportCoSignatureEntity> entities) {
        entities.forEach(e -> log.info("Co-signature tx for report {} signer {}: {}", e.getReportId(), e.getAid(),
                e.getL1SubmissionData().map(Object::toString).orElse("no submission data")));
        // LOB-2526: a co-signer transaction changes the status of its report
        reportLedgerStatusAggregator.notifyReports(organisationId,
                entities.stream().map(ReportCoSignatureEntity::getReportId).collect(Collectors.toSet()));
    }

}
