package org.cardanofoundation.lob.app.document_vault.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.util.Optional;

import io.vavr.control.Either;

import org.junit.jupiter.api.Test;

import org.cardanofoundation.lob.app.blockchain_common.service_assistance.Cip170MetadataFactory;
import org.cardanofoundation.lob.app.blockchain_common.service_assistance.DocumentIpfsSerialiser;
import org.cardanofoundation.lob.app.blockchain_common.service_assistance.DocumentMetadataSerialiser;
import org.cardanofoundation.lob.app.document_vault.domain.entity.VaultDocumentEntity;
import org.cardanofoundation.lob.app.document_vault.repository.DocumentAttestationFreezeRepository;
import org.cardanofoundation.lob.app.organisation.OrganisationPublicApiIF;
import org.cardanofoundation.lob.app.support.security.KeycloakSecurityHelper;
import org.cardanofoundation.lob.app.support.security.access.PermissionChecker;

/**
 * The vLEI wallet endpoints only need vlei_wallet:use; attesting a document is publishing it, so it still needs
 * document_vault:publish, now checked on the document's own organisation (LOB-2501).
 */
class DocumentAttestationTargetProviderAuthorizeTest {

    private static final String ORG = "org-1";
    private static final String DOCUMENT_ID = "doc-1";
    private static final String USER = "user-1";

    private final VaultDocumentService vaultDocumentService = mock(VaultDocumentService.class);
    private final PermissionChecker permissions = mock(PermissionChecker.class);
    private final DocumentAttestationTargetProvider provider = new DocumentAttestationTargetProvider(vaultDocumentService,
            mock(DocumentIpfsSerialiser.class), mock(DocumentMetadataSerialiser.class), mock(OrganisationPublicApiIF.class),
            Optional.empty(), mock(Cip170MetadataFactory.class), mock(DocumentAttestationFreezeRepository.class),
            mock(KeycloakSecurityHelper.class), permissions, Clock.systemUTC(), 1447);

    private void documentOf(String organisationId) {
        VaultDocumentEntity document = mock(VaultDocumentEntity.class);
        when(document.getOrganisationId()).thenReturn(organisationId);
        when(vaultDocumentService.loadForAttestation(DOCUMENT_ID, USER)).thenReturn(Either.right(document));
    }

    @Test
    void aDocumentPublisher_mayAttest() {
        documentOf(ORG);
        when(permissions.can(ORG, "document_vault", "publish")).thenReturn(true);

        assertThat(provider.authorize(DOCUMENT_ID, USER)).isEmpty();
    }

    @Test
    void someoneWhoCanOnlyUseTheWallet_mayNotAttestADocument() {
        documentOf(ORG);
        when(permissions.can(ORG, "document_vault", "publish")).thenReturn(false);

        assertThat(provider.authorize(DOCUMENT_ID, USER)).get().satisfies(p -> {
            assertThat(p.getStatus()).isEqualTo(403);
            assertThat(p.getTitle()).isEqualTo("DOCUMENT_ATTEST_NOT_ALLOWED");
        });
    }
}
