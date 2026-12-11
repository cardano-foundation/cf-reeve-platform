package org.cardanofoundation.lob.app.reporting.service.attestation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.beans.factory.ObjectProvider;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.cardanofoundation.lob.app.blockchain_common.domain.attestation.AttestationState;
import org.cardanofoundation.lob.app.blockchain_common.domain.attestation.AttestationView;
import org.cardanofoundation.lob.app.keri_attestation.publishing_set.PreparedPublishingSet;
import org.cardanofoundation.lob.app.keri_attestation.publishing_set.PublishingSetApi;
import org.cardanofoundation.lob.app.keri_attestation.publishing_set.PublishingSetApi.RecordSigning;
import org.cardanofoundation.lob.app.keri_attestation.publishing_set.PublishingSetState;
import org.cardanofoundation.lob.app.organisation.OrganisationPublicApiIF;
import org.cardanofoundation.lob.app.organisation.domain.entity.Organisation;
import org.cardanofoundation.lob.app.reporting.model.entity.ReportAttestationTransactionEntity;
import org.cardanofoundation.lob.app.reporting.model.entity.ReportEntity;
import org.cardanofoundation.lob.app.reporting.repository.ReportAttestationTransactionRepository;

class ReportAttestationViewServiceTest {

    private static final String ORG = "org-1";
    private static final LocalDateTime SIGNED_AT = LocalDateTime.of(2026, 12, 9, 21, 20);

    private PublishingSetApi api;
    private ObjectProvider<PublishingSetApi> apiProvider;
    private ReportAttestationTransactionRepository transactions;
    private ReportAttestationViewService service;
    private ReportEntity report;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        api = mock(PublishingSetApi.class);
        apiProvider = mock(ObjectProvider.class);
        when(apiProvider.getIfAvailable()).thenReturn(api);
        OrganisationPublicApiIF organisations = mock(OrganisationPublicApiIF.class);
        when(organisations.findByOrganisationId(ORG)).thenReturn(Optional.of(Organisation.builder().id(ORG)
                .name("Cardano Foundation").lei("9845REEVE0TEST0LEI80").build()));
        transactions = mock(ReportAttestationTransactionRepository.class);
        service = new ReportAttestationViewService(apiProvider, organisations, transactions);
        report = new ReportEntity();
        report.setId("r1");
        report.setName("v3");
    }

    private static PreparedPublishingSet.Signature signature(String aid, String name) {
        return new PreparedPublishingSet.Signature("user-" + aid, aid, "Esaid", "1", SIGNED_AT, true, name, "Foundation Employee");
    }

    private void signing(PublishingSetState state, LocalDateTime expiresAt, int required, PreparedPublishingSet.Signature... signatures) {
        when(api.latestSigning(eq(ORG), eq("REPORT"), anyList()))
                .thenReturn(Map.of("r1", new RecordSigning("r1", "set-1", state, expiresAt, required, List.of(signatures))));
    }

    @Test
    void neverAttested_isUnattested() {
        when(api.latestSigning(eq(ORG), eq("REPORT"), anyList())).thenReturn(Map.of());

        assertThat(service.summaries(ORG, List.of(report)).get("r1").state()).isEqualTo(AttestationState.UNATTESTED);
        assertThat(service.details(ORG, report).state()).isEqualTo(AttestationState.UNATTESTED);
    }

    @Test
    void withoutKeriAttestation_everythingIsUnattested_andNothingIsQueried() {
        when(apiProvider.getIfAvailable()).thenReturn(null);

        assertThat(service.summaries(ORG, List.of(report)).get("r1").state()).isEqualTo(AttestationState.UNATTESTED);
        verify(transactions, never()).findByReportId("r1");
    }

    @Test
    void openSet_isPendingSignatures_withTheCount() {
        signing(PublishingSetState.PENDING_SIGNATURES, LocalDateTime.now().plusDays(7), 3, signature("Ea", "Ada"));

        AttestationView summary = service.summaries(ORG, List.of(report)).get("r1");

        assertThat(summary.state()).isEqualTo(AttestationState.PENDING_SIGNATURES);
        assertThat(summary.signatures()).isEqualTo(1);
        assertThat(summary.requiredSignatures()).isEqualTo(3);
        assertThat(summary.signers()).isNull();
    }

    @Test
    void expiredOpenSet_isUnattested() {
        signing(PublishingSetState.PENDING_SIGNATURES, LocalDateTime.now().minusMinutes(1), 3, signature("Ea", "Ada"));

        assertThat(service.summaries(ORG, List.of(report)).get("r1").state()).isEqualTo(AttestationState.UNATTESTED);
    }

    @Test
    void signedSet_detailsCarryTheLeiAndEverySignerWithTheirTransaction() {
        signing(PublishingSetState.SIGNED, LocalDateTime.now(), 2, signature("Ea", "Ada"), signature("Eb", null));
        ReportAttestationTransactionEntity tx = new ReportAttestationTransactionEntity();
        tx.setReportId("r1");
        tx.setSignerAid("Ea");
        tx.setTxHash("3d3de1b3");
        tx.setBlockHeight(44388L);
        tx.setBlockTime(SIGNED_AT.plusMinutes(1));
        when(transactions.findByReportId("r1")).thenReturn(List.of(tx));

        AttestationView details = service.details(ORG, report);

        assertThat(details.state()).isEqualTo(AttestationState.ATTESTED);
        assertThat(details.module()).isEqualTo("REPORT");
        assertThat(details.title()).isEqualTo("v3");
        assertThat(details.organisationName()).isEqualTo("Cardano Foundation");
        assertThat(details.organisationLei()).isEqualTo("9845REEVE0TEST0LEI80");
        assertThat(details.signers()).hasSize(2);
        assertThat(details.signers().get(0)).satisfies(signer -> {
            assertThat(signer.name()).isEqualTo("Ada");
            assertThat(signer.credentialType()).isEqualTo("Foundation Employee");
            assertThat(signer.txHash()).isEqualTo("3d3de1b3");
            assertThat(signer.blockHeight()).isEqualTo(44388L);
        });
        // No name stored (signed before names were kept): the user id, and no transaction yet
        assertThat(details.signers().get(1)).satisfies(signer -> {
            assertThat(signer.name()).isEqualTo("user-Eb");
            assertThat(signer.txHash()).isNull();
        });
    }

    @Test
    void summaries_lookUpTheWholePageAtOnce() {
        ReportEntity other = new ReportEntity();
        other.setId("r2");
        when(api.latestSigning(eq(ORG), eq("REPORT"), anyList())).thenReturn(Map.of(
                "r1", new RecordSigning("r1", "set-1", PublishingSetState.SIGNED, LocalDateTime.now(), 1, List.of(signature("Ea", "Ada")))));

        Map<String, AttestationView> summaries = service.summaries(ORG, List.of(report, other));

        assertThat(summaries.get("r1").state()).isEqualTo(AttestationState.ATTESTED);
        assertThat(summaries.get("r1").organisationName()).isEqualTo("Cardano Foundation");
        assertThat(summaries.get("r2").state()).isEqualTo(AttestationState.UNATTESTED);
        verify(api).latestSigning(eq(ORG), eq("REPORT"), eq(List.of("r1", "r2")));
    }

}
