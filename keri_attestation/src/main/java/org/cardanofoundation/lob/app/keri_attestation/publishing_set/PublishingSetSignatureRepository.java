package org.cardanofoundation.lob.app.keri_attestation.publishing_set;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

public interface PublishingSetSignatureRepository extends JpaRepository<PublishingSetSignatureEntity, String> {

    List<PublishingSetSignatureEntity> findBySetIdOrderBySignedAtAsc(String setId);
}
