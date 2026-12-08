package org.cardanofoundation.lob.app.keri_attestation.publishing_set;

import org.springframework.data.jpa.repository.JpaRepository;

public interface PublishingSetPolicyRepository
        extends JpaRepository<PublishingSetPolicyEntity, PublishingSetPolicyEntity.Key> {
}
