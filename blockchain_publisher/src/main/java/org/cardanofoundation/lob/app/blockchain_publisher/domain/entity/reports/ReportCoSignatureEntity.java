package org.cardanofoundation.lob.app.blockchain_publisher.domain.entity.reports;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import jakarta.persistence.Access;
import jakarta.persistence.AccessType;
import jakarta.persistence.AttributeOverride;
import jakarta.persistence.AttributeOverrides;
import jakarta.persistence.Column;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityListeners;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.validation.constraints.NotBlank;

import javax.annotation.Nullable;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import org.springframework.data.domain.Persistable;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import org.cardanofoundation.lob.app.blockchain_common.domain.events.AttestedPublishBatch;
import org.cardanofoundation.lob.app.blockchain_publisher.domain.core.BlockchainPublishStatus;
import org.cardanofoundation.lob.app.blockchain_publisher.domain.entity.txs.L1SubmissionData;
import org.cardanofoundation.lob.app.blockchain_publisher.domain.publish.PublishableEntity;
import org.cardanofoundation.lob.app.support.spring_audit.CommonDateOnlyLockableEntity;

/**
 * One co-signer transaction of a multi-signature attested report (LOB-2461): the report's frozen
 * label-1447 bytes again, with this co-signer's label-170 {@code ATTEST}. The report transaction
 * itself ({@link ReportEntity}) carries the first signer; one of these exists per other signer.
 *
 * <p>Everything needed to rebuild the transaction is in {@link #attestation}, so a retry never asks
 * another module anything, and every retry publishes the same bytes and the same signature.
 */
@Getter
@Setter
@Entity(name = "blockchain_publisher.report.ReportCoSignatureEntity")
@Table(name = "blockchain_publisher_report_cosignature")
@Builder
@NoArgsConstructor
@AllArgsConstructor
@EntityListeners({ AuditingEntityListener.class })
@Access(AccessType.FIELD)
public class ReportCoSignatureEntity extends CommonDateOnlyLockableEntity implements Persistable<String>, PublishableEntity {

    @Id
    @Column(name = "id", nullable = false)
    private String id;

    @NotBlank
    @Column(name = "organisation_id", nullable = false)
    private String organisationId;

    @NotBlank
    @Column(name = "report_id", nullable = false)
    private String reportId;

    @NotBlank
    @Column(name = "aid", nullable = false)
    private String aid;

    /** The batch as this co-signer signed it ({@link AttestedPublishBatch#forCoSigner}). */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "attestation", columnDefinition = "jsonb", nullable = false)
    private AttestedPublishBatch attestation;

    @Nullable
    @Embedded
    @AttributeOverrides({
            @AttributeOverride(name = "transactionHash", column = @Column(name = "l1_transaction_hash")),
            @AttributeOverride(name = "absoluteSlot", column = @Column(name = "l1_absolute_slot")),
            @AttributeOverride(name = "creationSlot", column = @Column(name = "l1_creation_slot")),
            @AttributeOverride(name = "finalityScore", column = @Column(name = "l1_finality_score")),
            @AttributeOverride(name = "publishStatus", column = @Column(name = "l1_publish_status")),
            @AttributeOverride(name = "publishStatusErrorReason", column = @Column(name = "l1_publish_status_error_reason")),
            @AttributeOverride(name = "publishRetry", column = @Column(name = "l1_publish_retry"))
    })
    private L1SubmissionData l1SubmissionData;

    /** Block the transaction landed in (LOB-2526), set by the watchdog once it is on-chain. */
    @Column(name = "l1_block_height")
    @Nullable
    private Long blockHeight;

    /** Time of that block, UTC (LOB-2526). */
    @Column(name = "l1_block_time")
    @Nullable
    private LocalDateTime blockTime;

    /** Deterministic per (set, signer): a redelivered publish event finds the same row. */
    public static String idFor(String setId, String aid) {
        return UUID.nameUUIDFromBytes((setId + "|" + aid).getBytes(StandardCharsets.UTF_8)).toString();
    }

    public static ReportCoSignatureEntity of(String organisationId, String reportId, AttestedPublishBatch reportBatch,
                                             AttestedPublishBatch.CoSignature coSigner) {
        return ReportCoSignatureEntity.builder()
                .id(idFor(reportBatch.setId(), coSigner.aid()))
                .organisationId(organisationId)
                .reportId(reportId)
                .aid(coSigner.aid())
                .attestation(reportBatch.forCoSigner(coSigner))
                .l1SubmissionData(L1SubmissionData.builder()
                        .publishStatus(BlockchainPublishStatus.STORED)
                        .build())
                .build();
    }

    public Optional<L1SubmissionData> getL1SubmissionData() {
        return Optional.ofNullable(l1SubmissionData);
    }

    public void setL1SubmissionData(Optional<L1SubmissionData> l1SubmissionData) {
        this.l1SubmissionData = l1SubmissionData.orElse(null);
    }

    @Override
    public String getId() {
        return id;
    }

    @Override
    public String getOrganisationId() {
        return organisationId;
    }

    @Override
    public int hashCode() {
        return Objects.hashCode(id);
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj) {
            return true;
        }
        return obj instanceof ReportCoSignatureEntity other && Objects.equals(id, other.getId());
    }

}
