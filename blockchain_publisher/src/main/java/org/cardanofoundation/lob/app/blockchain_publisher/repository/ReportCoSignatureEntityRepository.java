package org.cardanofoundation.lob.app.blockchain_publisher.repository;

import java.time.LocalDateTime;
import java.util.Set;

import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import org.cardanofoundation.lob.app.blockchain_publisher.domain.core.BlockchainPublishStatus;
import org.cardanofoundation.lob.app.blockchain_publisher.domain.entity.reports.ReportCoSignatureEntity;

public interface ReportCoSignatureEntityRepository extends JpaRepository<ReportCoSignatureEntity, String> {

    @Query("""
            SELECT a FROM blockchain_publisher.report.ReportCoSignatureEntity a
            WHERE a.organisationId = :organisationId
            AND a.l1SubmissionData.publishStatus IN :publishStatuses
            AND (a.lockedAt IS NULL OR a.lockedAt < :lockTime)
            ORDER BY a.createdAt ASC, a.id ASC""")
    Set<ReportCoSignatureEntity> findFreeByStatus(@Param("organisationId") String organisationId,
                                          @Param("publishStatuses") Set<BlockchainPublishStatus> publishStatuses,
                                          @Param("lockTime") LocalDateTime lockTime,
                                          Limit limit);

    @Query("""
            SELECT a FROM blockchain_publisher.report.ReportCoSignatureEntity a
            WHERE a.organisationId = :organisationId
            AND a.l1SubmissionData.publishStatus IN :publishStatuses
            AND a.l1SubmissionData IS NOT NULL
            ORDER BY a.createdAt ASC, a.id ASC""")
    Set<ReportCoSignatureEntity> findDispatchedThatAreNotFinalizedYet(@Param("organisationId") String organisationId,
                                                              @Param("publishStatuses") Set<BlockchainPublishStatus> publishStatuses,
                                                              Limit limit);


    /** Every co-signer transaction of one report (LOB-2526: status aggregation and Retry Broadcast). */
    Set<ReportCoSignatureEntity> findByOrganisationIdAndReportId(String organisationId, String reportId);
}
