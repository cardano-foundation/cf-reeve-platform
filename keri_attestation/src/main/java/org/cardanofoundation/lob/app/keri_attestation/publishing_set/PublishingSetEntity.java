package org.cardanofoundation.lob.app.keri_attestation.publishing_set;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OrderBy;
import jakarta.persistence.PostLoad;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;

import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import org.springframework.data.domain.Persistable;

/**
 * A publishing set (vLEI epic): the records a user selected in one Publish &amp; Attest, frozen into K
 * publish batches, and the Merkle root the wallet signs once for all of them.
 *
 * <p>No FK to the records or the ceremony, like the ceremony table: a set outlives both and is purged
 * by age. Record locking is {@link PublishingSetRecordLockEntity}'s job.
 */
@Getter
@Setter
@NoArgsConstructor
@Entity(name = "keri_attestation.PublishingSetEntity")
@Table(name = "keri_publishing_set")
public class PublishingSetEntity implements Persistable<String> {

    @Id
    @Column(name = "id", nullable = false, length = 36)
    private String id;

    @Column(name = "organisation_id", nullable = false)
    private String organisationId;

    @Column(name = "module", nullable = false, length = 64)
    private String module;

    @Enumerated(EnumType.STRING)
    @Column(name = "state", nullable = false, length = 32)
    private PublishingSetState state;

    @Column(name = "record_count", nullable = false)
    private int recordCount;

    @Column(name = "batch_count", nullable = false)
    private int batchCount;

    /** qb64 Merkle root over the batch leaf digests: what the wallet signs. */
    @Column(name = "root", nullable = false)
    private String root;

    @Column(name = "metadata_label", nullable = false, length = 32)
    private String metadataLabel;

    @Column(name = "created_by", nullable = false)
    private String createdBy;

    /** The Publish &amp; Attest click. Written into every frozen manifest, so it must never change. */
    @Column(name = "submitted_at", nullable = false)
    private LocalDateTime submittedAt;

    @Column(name = "expires_at", nullable = false)
    private LocalDateTime expiresAt;

    // The creator's signature: the one written on-chain (170 ATTEST). Every signature, the creator's
    // included, is also in keri_publishing_set_signature.
    @Column(name = "ceremony_id", length = 36)
    private String ceremonyId;

    @Column(name = "attester_aid")
    private String attesterAid;

    @Column(name = "payload_said")
    private String payloadSaid;

    @Column(name = "kel_sequence", length = 64)
    private String kelSequence;

    @Column(name = "signed_at")
    private LocalDateTime signedAt;

    @Column(name = "released_at")
    private LocalDateTime releasedAt;

    /** Signatures this set needs before it is published, copied from the organisation's policy at prepare. */
    @Column(name = "required_signatures", nullable = false)
    private int requiredSignatures = 1;

    /** The co-signer whose reject ended the session (decision D7), if that is how it ended. */
    @Column(name = "rejected_by")
    private String rejectedBy;

    /** LOB-2531: the rejecting co-signer's Reeve username, shown to the other signers instead of the id. */
    @Column(name = "rejected_by_name")
    private String rejectedByName;

    @Column(name = "rejected_at")
    private LocalDateTime rejectedAt;

    @OneToMany(mappedBy = "setId", cascade = CascadeType.ALL, fetch = FetchType.EAGER)
    @OrderBy("batchIndex ASC")
    private List<PublishingSetBatchEntity> batches = new ArrayList<>();

    @Transient
    private boolean isNew = true;

    @PostLoad
    void markNotNew() {
        this.isNew = false;
    }

    @Override
    public boolean isNew() {
        return isNew;
    }
}
