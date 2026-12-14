package org.cardanofoundation.lob.app.keri_attestation.publishing_set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.cardanofoundation.lob.app.keri_attestation.domain.entity.KeriAttestationCeremonyEntity;
import org.cardanofoundation.lob.app.keri_attestation.domain.entity.KeriIdentityLinkEntity;
import org.cardanofoundation.lob.app.keri_attestation.repository.KeriAttestationCeremonyRepository;
import org.cardanofoundation.lob.app.keri_attestation.repository.KeriIdentityLinkRepository;

class SignerDetailsResolverTest {

    private KeriIdentityLinkRepository links;
    private KeriAttestationCeremonyRepository ceremonies;
    private SignerDetailsResolver resolver;

    @BeforeEach
    void setUp() {
        links = mock(KeriIdentityLinkRepository.class);
        ceremonies = mock(KeriAttestationCeremonyRepository.class);
        resolver = new SignerDetailsResolver(links, ceremonies);
        KeriAttestationCeremonyEntity ceremony = new KeriAttestationCeremonyEntity();
        ceremony.setUserName("alice");
        when(ceremonies.findById("cer-1")).thenReturn(Optional.of(ceremony));
    }

    @Test
    void theCredentialsNameWins() {
        KeriIdentityLinkEntity link = new KeriIdentityLinkEntity();
        link.setHolderName("Alice Smith");
        link.setCredentialType("Foundation Employee");
        when(links.findById("user-1")).thenReturn(Optional.of(link));

        SignerDetailsResolver.SignerDetails details = resolver.resolve("user-1", "cer-1");

        assertThat(details.name()).isEqualTo("Alice Smith");
        assertThat(details.credentialType()).isEqualTo("Foundation Employee");
    }

    @Test
    void withoutANameOnTheCredential_theReeveUsernameIsUsed() {
        KeriIdentityLinkEntity link = new KeriIdentityLinkEntity();
        link.setCredentialType("Foundation Employee");
        when(links.findById("user-1")).thenReturn(Optional.of(link));

        assertThat(resolver.resolve("user-1", "cer-1").name()).isEqualTo("alice");
    }

    @Test
    void withNoLink_theUsernameAndNoCredentialType() {
        when(links.findById("user-1")).thenReturn(Optional.empty());

        SignerDetailsResolver.SignerDetails details = resolver.resolve("user-1", "cer-1");

        assertThat(details.name()).isEqualTo("alice");
        assertThat(details.credentialType()).isNull();
    }

}
