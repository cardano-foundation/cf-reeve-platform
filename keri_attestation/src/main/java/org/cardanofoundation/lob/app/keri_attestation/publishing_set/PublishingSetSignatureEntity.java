package org.cardanofoundation.lob.app.keri_attestation.publishing_set;

import java.time.LocalDateTime;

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
 * One signature collected for a {@link PublishingSetEntity} (multi-signature, LOB-2461): a wallet
 * anchored the set's root in its KEL through its own ceremony. The creator's signature is the one that
 * goes on-chain; every signature is kept as the audit trail (who, which identifier, when). Immutable.
 */
@Getter
@Setter
@NoArgsConstructor
@Entity(name = "keri_attestation.PublishingSetSignatureEntity")
@Table(name = "keri_publishing_set_signature")
public class PublishingSetSignatureEntity implements Persistable<String> {

    @Id
    @Column(name = "id", nullable = false, length = 36)
    private String id;

    @Column(name = "set_id", nullable = false, length = 36)
    private String setId;

    @Column(name = "ceremony_id", nullable = false, length = 36)
    private String ceremonyId;

    @Column(name = "user_id", nullable = false)
    private String userId;

    @Column(name = "aid", nullable = false)
    private String aid;

    /** Who signed, as shown in the attestation details: the credential holder's name, or the Reeve username (LOB-2534). */
    @Column(name = "signer_name")
    private String signerName;

    /** The signer's credential type at signing time, e.g. "Foundation Employee" (LOB-2534). */
    @Column(name = "credential_type")
    private String credentialType;

    @Column(name = "payload_said", nullable = false)
    private String payloadSaid;

    @Column(name = "kel_sequence", nullable = false, length = 64)
    private String kelSequence;

    @Column(name = "signed_at", nullable = false)
    private LocalDateTime signedAt;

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
