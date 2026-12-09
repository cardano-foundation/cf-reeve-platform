package org.cardanofoundation.lob.app.keri_attestation.publishing_set;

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

/**
 * "Record X of module M is in set S" (decision D8: records are locked at the Publish &amp; Attest click).
 * A partial unique index on {@code (module, record_id) WHERE active} is what stops two sets from
 * holding the same record, across pods; the service only reacts to its violation.
 */
@Getter
@Setter
@NoArgsConstructor
@Entity(name = "keri_attestation.PublishingSetRecordLockEntity")
@Table(name = "keri_publishing_set_record")
public class PublishingSetRecordLockEntity implements Persistable<String> {

    @Id
    @Column(name = "id", nullable = false, length = 36)
    private String id;

    @Column(name = "set_id", nullable = false, length = 36)
    private String setId;

    @Column(name = "module", nullable = false, length = 64)
    private String module;

    @Column(name = "record_id", nullable = false)
    private String recordId;

    @Column(name = "active", nullable = false)
    private boolean active;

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
