package org.cardanofoundation.lob.app.reporting.service.attestation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.Test;

import org.cardanofoundation.lob.app.organisation.OrganisationPublicApiIF;
import org.cardanofoundation.lob.app.reporting.repository.ReportingRepository;
import org.cardanofoundation.lob.app.support.security.access.PermissionChecker;

/**
 * The vLEI wallet endpoints only need vlei_wallet:use; signing a report also needs reports:attest (LOB-2501).
 */
class ReportPublishingSetModuleAuthorizeTest {

    private static final String ORG = "org-1";

    private final ReportingRepository reportRepository = mock(ReportingRepository.class);
    private final PermissionChecker permissions = mock(PermissionChecker.class);
    private final ReportPublishingSetModule module = new ReportPublishingSetModule(reportRepository,
            mock(OrganisationPublicApiIF.class), mock(ReportAttestedPublisher.class), permissions);

    @Test
    void withoutReportsAttest_signingIsRefused_beforeTheReportIsEvenLoaded() {
        when(permissions.can(ORG, "reports", "attest")).thenReturn(false);

        var problem = module.authorize(ORG, List.of("report-1"), "user-1");

        assertThat(problem).get().satisfies(p -> {
            assertThat(p.getStatus()).isEqualTo(403);
            assertThat(p.getTitle()).isEqualTo("REPORT_ATTEST_NOT_ALLOWED");
        });
        verifyNoInteractions(reportRepository);
    }
}
