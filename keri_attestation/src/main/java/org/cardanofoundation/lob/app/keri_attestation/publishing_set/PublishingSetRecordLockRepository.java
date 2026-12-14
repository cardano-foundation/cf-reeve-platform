package org.cardanofoundation.lob.app.keri_attestation.publishing_set;

import java.util.Collection;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface PublishingSetRecordLockRepository extends JpaRepository<PublishingSetRecordLockEntity, String> {

    List<PublishingSetRecordLockEntity> findByModuleAndRecordIdInAndActiveTrue(String module, Collection<String> recordIds);

    List<PublishingSetRecordLockEntity> findBySetId(String setId);

    /** Every set a record was ever in, active or not (LOB-2534: attestation state of a record). */
    List<PublishingSetRecordLockEntity> findByModuleAndRecordIdIn(String module, Collection<String> recordIds);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update keri_attestation.PublishingSetRecordLockEntity l set l.active = false where l.setId = :setId")
    int deactivateBySetId(@Param("setId") String setId);
}
