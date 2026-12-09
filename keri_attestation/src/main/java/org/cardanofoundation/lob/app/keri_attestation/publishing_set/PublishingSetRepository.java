package org.cardanofoundation.lob.app.keri_attestation.publishing_set;

import java.util.List;
import java.util.Optional;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface PublishingSetRepository extends JpaRepository<PublishingSetEntity, String> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from keri_attestation.PublishingSetEntity s where s.id = :id")
    Optional<PublishingSetEntity> findByIdForUpdate(@Param("id") String id);

    Optional<PublishingSetEntity> findByIdAndOrganisationId(String id, String organisationId);

    List<PublishingSetEntity> findByOrganisationIdAndModuleAndState(String organisationId, String module,
                                                                     PublishingSetState state);
}
