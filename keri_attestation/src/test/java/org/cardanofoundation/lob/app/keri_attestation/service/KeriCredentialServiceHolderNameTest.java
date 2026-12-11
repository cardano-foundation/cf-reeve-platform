package org.cardanofoundation.lob.app.keri_attestation.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;

import org.junit.jupiter.api.Test;

class KeriCredentialServiceHolderNameTest {

    @Test
    void vleiRoleCredential_usesPersonLegalName() {
        assertThat(KeriCredentialService.holderName(Map.of("personLegalName", " Jane Doe ", "firstName", "x")))
                .isEqualTo("Jane Doe");
    }

    @Test
    void otherCredentials_useFirstAndLastName() {
        assertThat(KeriCredentialService.holderName(Map.of("firstName", "Ada", "lastName", "Lovelace", "email", "a@b.c")))
                .isEqualTo("Ada Lovelace");
        assertThat(KeriCredentialService.holderName(Map.of("lastName", "Lovelace"))).isEqualTo("Lovelace");
    }

    @Test
    void noNameClaims_givesNull() {
        assertThat(KeriCredentialService.holderName(Map.of("email", "a@b.c"))).isNull();
        assertThat(KeriCredentialService.holderName(null)).isNull();
    }

}
