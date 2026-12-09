package org.cardanofoundation.lob.app.keri_attestation.publishing_set;

import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PostLoad;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;

import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import org.springframework.data.domain.Persistable;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** One publish batch of a {@link PublishingSetEntity}: one future Cardano transaction. Immutable once written. */
@Getter
@Setter
@NoArgsConstructor
@Entity(name = "keri_attestation.PublishingSetBatchEntity")
@Table(name = "keri_publishing_set_batch")
public class PublishingSetBatchEntity implements Persistable<String> {

    @Id
    @Column(name = "id", nullable = false, length = 36)
    private String id;

    @Column(name = "set_id", nullable = false, length = 36)
    private String setId;

    @Column(name = "batch_index", nullable = false)
    private int batchIndex;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "record_ids", nullable = false, columnDefinition = "jsonb")
    private List<String> recordIds;

    /** The exact label-1447 CBOR this batch is published with. */
    @Column(name = "metadata_cbor", nullable = false)
    private byte[] metadataCbor;

    /** qb64 Merkle leaf of {@link #metadataCbor}. */
    @Column(name = "leaf_digest", nullable = false)
    private String leafDigest;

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
