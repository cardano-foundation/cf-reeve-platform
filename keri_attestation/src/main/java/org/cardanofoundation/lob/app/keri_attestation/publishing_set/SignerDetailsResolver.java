package org.cardanofoundation.lob.app.keri_attestation.publishing_set;

import java.util.Optional;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Component;

import org.cardanofoundation.lob.app.keri_attestation.domain.entity.KeriAttestationCeremonyEntity;
import org.cardanofoundation.lob.app.keri_attestation.domain.entity.KeriIdentityLinkEntity;
import org.cardanofoundation.lob.app.keri_attestation.repository.KeriAttestationCeremonyRepository;
import org.cardanofoundation.lob.app.keri_attestation.repository.KeriIdentityLinkRepository;

/**
 * Who a signature belongs to, as shown in the attestation details (LOB-2534): the name the signer's credential
 * states, or else the Reeve username of whoever started the signing, plus the credential type. Read when the
 * signature is recorded and stored with it, so a later relink never changes who signed.
 */
@Component
@RequiredArgsConstructor
public class SignerDetailsResolver {

    private final KeriIdentityLinkRepository identityLinkRepository;
    private final KeriAttestationCeremonyRepository ceremonyRepository;

    public SignerDetails resolve(String userId, String ceremonyId) {
        Optional<KeriIdentityLinkEntity> link = identityLinkRepository.findById(userId);
        String name = link.map(KeriIdentityLinkEntity::getHolderName)
                .or(() -> ceremonyRepository.findById(ceremonyId).map(KeriAttestationCeremonyEntity::getUserName))
                .orElse(null);

        return new SignerDetails(name, link.map(KeriIdentityLinkEntity::getCredentialType).orElse(null));
    }

    public record SignerDetails(String name, String credentialType) {
    }

}
