package org.cardanofoundation.lob.app.keri_attestation.publishing_set;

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

import org.hibernate.envers.Audited;

/**
 * An organisation's signing rule for one module (LOB-2461-BE-governance-multisig): how many people must
 * sign a publishing set before it is published. No row means one signature (today's behaviour).
 * Eligible roles are not modelled here: who may sign is the module's publish permission in Keycloak.
 */
@Getter
@Setter
@NoArgsConstructor
@Audited
@Entity(name = "keri_attestation.PublishingSetPolicyEntity")
@Table(name = "keri_publishing_set_policy")
@IdClass(PublishingSetPolicyEntity.Key.class)
public class PublishingSetPolicyEntity {

    @Id
    @Column(name = "organisation_id", nullable = false)
    private String organisationId;

    @Id
    @Column(name = "module", nullable = false, length = 64)
    private String module;

    @Column(name = "required_signatures", nullable = false)
    private int requiredSignatures;

    @Enumerated(EnumType.STRING)
    @Column(name = "attestation_mode", nullable = false, length = 16)
    private AttestationMode attestationMode = AttestationMode.OPTIONAL;

    @Column(name = "updated_by", nullable = false)
    private String updatedBy;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @EqualsAndHashCode
    public static class Key implements Serializable {
        private String organisationId;
        private String module;
    }
}
