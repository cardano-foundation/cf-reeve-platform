package org.cardanofoundation.lob.app.blockchain_publisher.service.publish.report;

import static org.cardanofoundation.lob.app.blockchain_publisher.service.event_publish.LedgerUpdatedEventPublisher.BLOCKCHAIN_TYPE;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

import org.cardanofoundation.lob.app.blockchain_common.domain.BlockchainReceipt;
import org.cardanofoundation.lob.app.blockchain_common.domain.LedgerDispatchStatus;
import org.cardanofoundation.lob.app.blockchain_common.domain.LedgerStatusUpdate;
import org.cardanofoundation.lob.app.blockchain_common.domain.LedgerUpdateType;
import org.cardanofoundation.lob.app.blockchain_common.domain.LedgerUpdatedEvent;
import org.cardanofoundation.lob.app.blockchain_publisher.domain.entity.reports.ReportEntity;
import org.cardanofoundation.lob.app.blockchain_publisher.domain.entity.txs.L1SubmissionData;
import org.cardanofoundation.lob.app.blockchain_publisher.domain.publish.PublishableEntity;
import org.cardanofoundation.lob.app.blockchain_publisher.repository.ReportCoSignatureEntityRepositoryGateway;
import org.cardanofoundation.lob.app.blockchain_publisher.repository.ReportEntityRepositoryGateway;
import org.cardanofoundation.lob.app.blockchain_publisher.service.BlockchainPublishStatusMapper;

/**
 * LOB-2526: a report can be several Cardano transactions (the report itself plus one per co-signer). Reporting must
 * see ONE status that covers all of them, so a co-signer transaction that failed is never hidden behind a finalised
 * report transaction. The least advanced transaction wins: FAILED, then not yet sent, then dispatched, completed,
 * finalised. The receipt stays the report transaction's own hash.
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class ReportLedgerStatusAggregator {

    private static final List<LedgerDispatchStatus> WORST_FIRST = List.of(
            LedgerDispatchStatus.FAILED,
            LedgerDispatchStatus.NOT_DISPATCHED,
            LedgerDispatchStatus.MARK_DISPATCH,
            LedgerDispatchStatus.RETRYING,
            LedgerDispatchStatus.DISPATCHED,
            LedgerDispatchStatus.COMPLETED,
            LedgerDispatchStatus.FINALIZED);

    private final ReportEntityRepositoryGateway reportRepository;
    private final ReportCoSignatureEntityRepositoryGateway coSignatureRepository;
    private final BlockchainPublishStatusMapper statusMapper;
    private final ApplicationEventPublisher applicationEventPublisher;

    public void notifyReports(String organisationId, Set<String> reportIds) {
        Set<LedgerStatusUpdate> updates = reportIds.stream()
                .map(reportId -> statusOf(organisationId, reportId))
                .flatMap(Optional::stream)
                .collect(Collectors.toSet());
        if (updates.isEmpty()) {
            return;
        }

        log.info("Sending REPORT ledger updated event for organisation:{}, statuses:{}", organisationId, updates);
        applicationEventPublisher.publishEvent(LedgerUpdatedEvent.builder()
                .organisationId(organisationId)
                .type(LedgerUpdateType.REPORT)
                .statusUpdates(updates)
                .build());
    }

    Optional<LedgerStatusUpdate> statusOf(String organisationId, String reportId) {
        Optional<ReportEntity> report = reportRepository.findReport(organisationId, reportId);
        if (report.isEmpty()) {
            return Optional.empty();
        }

        List<PublishableEntity> transactions = new ArrayList<>();
        transactions.add(report.get());
        transactions.addAll(coSignatureRepository.findByReport(organisationId, reportId));

        PublishableEntity worst = transactions.stream()
                .min(Comparator.comparingInt(this::rank))
                .orElseThrow();
        String reportTxHash = report.get().getL1SubmissionData().flatMap(L1SubmissionData::getTransactionHash).orElse(null);

        return Optional.of(new LedgerStatusUpdate(
                reportId,
                status(worst),
                worst.getL1SubmissionData().flatMap(L1SubmissionData::getPublishStatusErrorReason).orElse(null),
                Set.of(new BlockchainReceipt(BLOCKCHAIN_TYPE, reportTxHash))));
    }

    private int rank(PublishableEntity entity) {
        return WORST_FIRST.indexOf(status(entity));
    }

    private LedgerDispatchStatus status(PublishableEntity entity) {
        Optional<L1SubmissionData> data = entity.getL1SubmissionData();

        return statusMapper.convert(data.flatMap(L1SubmissionData::getPublishStatus),
                data.flatMap(L1SubmissionData::getFinalityScore));
    }

}
