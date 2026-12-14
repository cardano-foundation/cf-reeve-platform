package org.cardanofoundation.lob.app.blockchain_publisher.repository;

import static org.cardanofoundation.lob.app.blockchain_publisher.domain.core.BlockchainPublishStatus.notFinalisedButVisibleOnChain;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Set;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import org.cardanofoundation.lob.app.blockchain_publisher.domain.core.BlockchainPublishStatus;
import org.cardanofoundation.lob.app.blockchain_publisher.domain.entity.reports.ReportCoSignatureEntity;

@Service
@RequiredArgsConstructor
@Slf4j
@Transactional(readOnly = true)
public class ReportCoSignatureEntityRepositoryGateway {

    private final ReportCoSignatureEntityRepository coSignatureRepository;
    private final Clock clock;

    @Value("${lob.blockchain_publisher.dispatcher.lock_timeout:PT3H}")
    private Duration lockTimeoutDuration;

    public Set<ReportCoSignatureEntity> findReadyToBeDispatched(String organisationId, int pullBatchSize) {
        return coSignatureRepository.findFreeByStatus(
                organisationId,
                BlockchainPublishStatus.toDispatchStatuses(),
                LocalDateTime.now(clock).minus(lockTimeoutDuration),
                Limit.of(pullBatchSize));
    }

    public Set<ReportCoSignatureEntity> findDispatchedThatAreNotFinalizedYet(String organisationId, Limit limit) {
        return coSignatureRepository.findDispatchedThatAreNotFinalizedYet(organisationId, notFinalisedButVisibleOnChain(), limit);
    }

    /**
     * Idempotent per (set, co-signer): a redelivered report publish event must not queue a second
     * transaction for a signer that already has one.
     */
    @Transactional
    public void storeIfAbsent(ReportCoSignatureEntity entity) {
        if (coSignatureRepository.existsById(entity.getId())) {
            log.info("Co-signature tx already queued for report:{} signer:{} - ignoring duplicate", entity.getReportId(), entity.getAid());

            return;
        }
        coSignatureRepository.save(entity);
    }

    public Set<ReportCoSignatureEntity> findByReport(String organisationId, String reportId) {
        return coSignatureRepository.findByOrganisationIdAndReportId(organisationId, reportId);
    }

    @Transactional
    public void store(ReportCoSignatureEntity entity) {
        coSignatureRepository.save(entity);
    }

    @Transactional
    public void storeAll(Set<ReportCoSignatureEntity> entities) {
        coSignatureRepository.saveAll(entities);
    }

    @Transactional
    public void lock(Set<ReportCoSignatureEntity> batch) {
        batch.forEach(entity -> entity.setLockedAt(LocalDateTime.now(clock)));
        coSignatureRepository.saveAll(batch);
    }

    @Transactional
    public void unlock(Set<ReportCoSignatureEntity> batch) {
        batch.forEach(entity -> entity.setLockedAt(null));
        coSignatureRepository.saveAll(batch);
    }

}
