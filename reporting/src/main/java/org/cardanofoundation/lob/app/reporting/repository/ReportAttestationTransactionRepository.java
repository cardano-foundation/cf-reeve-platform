package org.cardanofoundation.lob.app.reporting.repository;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

import org.cardanofoundation.lob.app.reporting.model.entity.ReportAttestationTransactionEntity;

public interface ReportAttestationTransactionRepository
        extends JpaRepository<ReportAttestationTransactionEntity, ReportAttestationTransactionEntity.Key> {

    List<ReportAttestationTransactionEntity> findByReportId(String reportId);

}
