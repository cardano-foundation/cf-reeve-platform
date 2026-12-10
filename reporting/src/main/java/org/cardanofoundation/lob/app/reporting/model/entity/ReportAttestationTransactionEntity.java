package org.cardanofoundation.lob.app.reporting.model.entity;

import java.io.Serializable;
import java.time.LocalDateTime;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;

import lombok.AllArgsConstructor;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import org.cardanofoundation.lob.app.blockchain_common.domain.LedgerDispatchStatus;

/** One Cardano transaction of an attested report: whose signature it carries and where it landed (LOB-2534). */
@Getter
@Setter
@NoArgsConstructor
@Entity(name = "reporting.ReportAttestationTransactionEntity")
@Table(name = "report_attestation_transaction")
@IdClass(ReportAttestationTransactionEntity.Key.class)
public class ReportAttestationTransactionEntity {

    @Id
    @Column(name = "report_id", nullable = false)
    private String reportId;

    @Id
    @Column(name = "signer_aid", nullable = false)
    private String signerAid;

    @Column(name = "tx_hash", length = 64)
    private String txHash;

    @Column(name = "block_height")
    private Long blockHeight;

    @Column(name = "block_time")
    private LocalDateTime blockTime;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", length = 32)
    private LedgerDispatchStatus status;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @EqualsAndHashCode
    public static class Key implements Serializable {
        private String reportId;
        private String signerAid;
    }

}
