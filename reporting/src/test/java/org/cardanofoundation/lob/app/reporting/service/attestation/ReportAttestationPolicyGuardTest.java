package org.cardanofoundation.lob.app.reporting.service.attestation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.Optional;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.ProblemDetail;

import com.bloxbean.cardano.client.metadata.MetadataMap;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.cardanofoundation.lob.app.keri_attestation.publishing_set.AttestationMode;
import org.cardanofoundation.lob.app.keri_attestation.publishing_set.PublishingSetApi;
import org.cardanofoundation.lob.app.keri_attestation.publishing_set.PublishingSetContext;
import org.cardanofoundation.lob.app.organisation.OrganisationPublicApiIF;
import org.cardanofoundation.lob.app.organisation.domain.entity.Organisation;
import org.cardanofoundation.lob.app.reporting.model.entity.ReportEntity;
import org.cardanofoundation.lob.app.reporting.model.entity.ReportTemplateEntity;
import org.cardanofoundation.lob.app.reporting.model.enums.DataMode;
import org.cardanofoundation.lob.app.reporting.model.enums.IntervalType;
import org.cardanofoundation.lob.app.reporting.model.enums.ReportTemplateType;

class ReportAttestationPolicyGuardTest {

    private static final String ORG = "org-1";
    private static final String LEI = "9845REEVE0TEST0LEI80";

    private PublishingSetApi api;
    private ObjectProvider<PublishingSetApi> apiProvider;
    private OrganisationPublicApiIF organisations;
    private ReportAttestationPolicyGuard guard;
    private Organisation organisation;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        api = mock(PublishingSetApi.class);
        apiProvider = mock(ObjectProvider.class);
        when(apiProvider.getIfAvailable()).thenReturn(api);
        organisations = mock(OrganisationPublicApiIF.class);
        organisation = Organisation.builder().id(ORG).name("Org").taxIdNumber("1").currencyId("ISO_4217:EUR")
                .countryCode("IE").build();
        when(organisations.findByOrganisationId(ORG)).thenReturn(Optional.of(organisation));
        guard = new ReportAttestationPolicyGuard(apiProvider, organisations);
    }

    private void policy(AttestationMode mode) {
        when(api.signingPolicy(ORG, "REPORT")).thenReturn(new PublishingSetApi.SigningPolicy(ORG, "REPORT", 1, mode));
    }

    @Test
    void plainPublish_isAllowedWhenOptional() {
        policy(AttestationMode.OPTIONAL);

        assertThat(guard.checkPlainPublishAllowed(ORG)).isEmpty();
    }

    @Test
    void plainPublish_isRefusedWhenMandatory() {
        policy(AttestationMode.MANDATORY);

        assertThat(guard.checkPlainPublishAllowed(ORG)).get()
                .extracting(ProblemDetail::getTitle).isEqualTo(ReportAttestationPolicyGuard.REPORT_ATTESTATION_REQUIRED);
        assertThat(guard.checkPlainPublishAllowed(ORG).get().getStatus()).isEqualTo(409);
    }

    @Test
    void plainPublish_isAlwaysAllowedWithoutKeriAttestation() {
        when(apiProvider.getIfAvailable()).thenReturn(null);

        assertThat(guard.checkPlainPublishAllowed(ORG)).isEmpty();
    }

    @Test
    void vleiConfigured_needsAnLei() {
        assertThat(guard.isVleiConfigured(ORG)).isFalse();
        assertThat(guard.checkVleiConfigured(ORG)).get()
                .extracting(ProblemDetail::getTitle).isEqualTo(ReportAttestationPolicyGuard.VLEI_NOT_CONFIGURED);

        organisation.setLei(LEI);

        assertThat(guard.isVleiConfigured(ORG)).isTrue();
        assertThat(guard.checkVleiConfigured(ORG)).isEmpty();
    }

    @Test
    void vleiConfigured_isFalseWithoutKeriAttestation_evenWithAnLei() {
        organisation.setLei(LEI);
        when(apiProvider.getIfAvailable()).thenReturn(null);

        assertThat(guard.isVleiConfigured(ORG)).isFalse();
    }

    @Test
    void attestedManifest_carriesTheOrganisationLei() {
        organisation.setLei(LEI);
        ReportTemplateEntity template = new ReportTemplateEntity();
        template.setReportTemplateType(ReportTemplateType.BALANCE_SHEET);
        ReportEntity report = new ReportEntity();
        report.setOrganisationId(ORG);
        report.setReportTemplate(template);
        report.setIntervalType(IntervalType.YEAR);
        report.setYear((short) 2026);
        report.setPeriod((short) 1);
        report.setDataMode(DataMode.USER);

        MetadataMap manifest = ReportPublishingSetModule.toAttestedManifest(report, organisation,
                new PublishingSetContext("set-1", Instant.parse("2026-12-09T10:00:00Z")));

        MetadataMap header = (MetadataMap) manifest.get("metadata");
        assertThat(header.get("lei")).isEqualTo(LEI);
        assertThat(header.get("set_id")).isEqualTo("set-1");
    }

}
