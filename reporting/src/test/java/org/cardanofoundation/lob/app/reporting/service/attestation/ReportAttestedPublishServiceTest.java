package org.cardanofoundation.lob.app.reporting.service.attestation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;

import io.vavr.control.Either;
import org.mockito.ArgumentCaptor;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.cardanofoundation.lob.app.blockchain_common.domain.LedgerDispatchStatus;
import org.cardanofoundation.lob.app.blockchain_common.domain.events.AttestedPublishBatch;
import org.cardanofoundation.lob.app.keri_attestation.publishing_set.AttestationMode;
import org.cardanofoundation.lob.app.keri_attestation.publishing_set.PreparedPublishingSet;
import org.cardanofoundation.lob.app.keri_attestation.publishing_set.PublishingSetApi;
import org.cardanofoundation.lob.app.keri_attestation.publishing_set.PublishingSetState;
import org.cardanofoundation.lob.app.reporting.dto.AttestationPolicyView;
import org.cardanofoundation.lob.app.reporting.dto.ReportResponseDto;
import org.cardanofoundation.lob.app.reporting.dto.events.PublishReportEvent;
import org.cardanofoundation.lob.app.reporting.dto.events.RetryReportBroadcastEvent;
import org.cardanofoundation.lob.app.reporting.mapper.ReportMapper;
import org.cardanofoundation.lob.app.reporting.model.entity.ReportEntity;
import org.cardanofoundation.lob.app.reporting.model.entity.ReportTemplateEntity;
import org.cardanofoundation.lob.app.reporting.model.enums.DataMode;
import org.cardanofoundation.lob.app.reporting.model.enums.IntervalType;
import org.cardanofoundation.lob.app.reporting.model.enums.ReportTemplateType;
import org.cardanofoundation.lob.app.reporting.repository.ReportingRepository;
import org.cardanofoundation.lob.app.support.security.AuthenticationUserService;
import org.cardanofoundation.lob.app.support.security.KeycloakSecurityHelper;

class ReportAttestedPublishServiceTest {

    private static final String ORG = "org-1";
    private static final String USER = "user-1";

    private ReportingRepository reportRepository;
    private ApplicationEventPublisher eventPublisher;
    private PublishingSetApi publishingSetApi;
    private ObjectProvider<PublishingSetApi> apiProvider;
    private ReportAttestedPublishService service;
    private ReportAttestationPolicyGuard policyGuard;
    private ReportEntity report;

    private final AttestedPublishBatch batch = new AttestedPublishBatch("set-1", 0, 1, "Eroot", List.of(), "1447",
            "a0", "Eaid", "Esaid", "3");

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        reportRepository = mock(ReportingRepository.class);
        eventPublisher = mock(ApplicationEventPublisher.class);
        publishingSetApi = mock(PublishingSetApi.class);
        apiProvider = mock(ObjectProvider.class);
        when(apiProvider.getIfAvailable()).thenReturn(publishingSetApi);
        KeycloakSecurityHelper securityHelper = mock(KeycloakSecurityHelper.class);
        when(securityHelper.getCurrentUserId()).thenReturn(USER);
        when(securityHelper.getCurrentUser()).thenReturn("Carla Cosigner");
        ReportMapper mapper = mock(ReportMapper.class);
        when(mapper.toResponseDto(any())).thenReturn(ReportResponseDto.builder().build());
        AuthenticationUserService users = mock(AuthenticationUserService.class);
        when(users.getCurrentUser()).thenReturn("alice");

        policyGuard = mock(ReportAttestationPolicyGuard.class);
        when(policyGuard.checkVleiConfigured(anyString())).thenReturn(Optional.empty());
        when(policyGuard.isVleiConfigured(anyString())).thenReturn(true);

        service = new ReportAttestedPublishService(reportRepository, mapper, securityHelper,
                new ReportAttestedPublisher(reportRepository, users, eventPublisher), apiProvider, policyGuard, eventPublisher);
        // default: the set is still waiting for its signature (not yet published server-side)
        when(publishingSetApi.get(anyString(), anyString())).thenReturn(Either.right(new PreparedPublishingSet(
                "set-1", "REPORT", List.of("report-1"), 1, 1, "Eroot", PublishingSetState.PREPARED, java.time.LocalDateTime.now().plusHours(1),
                "user-1", 1, List.of(), null, null)));

        report = new ReportEntity();
        report.setId("report-1");
        report.setOrganisationId(ORG);
        report.setReportTemplate(ReportTemplateEntity.builder().id("t").reportTemplateType(ReportTemplateType.BALANCE_SHEET)
                .ver(1L).dataMode(DataMode.SYSTEM).reportStandard("IFRS").build());
        report.setIntervalType(IntervalType.YEAR);
        report.setYear((short) 2025);
        report.setPeriod((short) 1);
        report.setDataMode(DataMode.SYSTEM);
        report.setReadyToPublish(true);
        report.setFields(new java.util.ArrayList<>());
        when(reportRepository.findByOrganisationIdAndIdForUpdate(ORG, "report-1")).thenReturn(Optional.of(report));
        when(reportRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
    }

    @Test
    void reject_passesTheRejectersNameSoOtherSignersSeeWhoRejected() {
        PreparedPublishingSet released = new PreparedPublishingSet("set-1", "REPORT", List.of("report-1"), 1, 1, "Eroot",
                PublishingSetState.RELEASED, java.time.LocalDateTime.now(), "user-1", 2, List.of(), USER, "Carla Cosigner");
        when(publishingSetApi.reject(ORG, "set-1", USER, "Carla Cosigner")).thenReturn(Either.right(released));

        assertThat(service.reject(ORG, "set-1").get().rejectedByName()).isEqualTo("Carla Cosigner");
    }

    @Test
    void publish_consumesTheSet_marksPublished_andEmitsTheSignedBatch() {
        when(publishingSetApi.consumeSigned(ORG, "set-1", "cer-1", "REPORT", List.of("report-1"), USER))
                .thenReturn(Either.right(List.of(batch)));

        Either<ProblemDetail, ReportResponseDto> result = service.publish(ORG, "report-1", "set-1", "cer-1");

        assertThat(result.isRight()).isTrue();
        assertThat(report.isLedgerDispatchApproved()).isTrue();
        assertThat(report.getReportStandard()).isEqualTo("IFRS");
        ArgumentCaptor<PublishReportEvent> event = ArgumentCaptor.forClass(PublishReportEvent.class);
        verify(eventPublisher).publishEvent(event.capture());
        assertThat(event.getValue().getAttestation()).isEqualTo(batch);
    }

    @Test
    void publish_whenTheSetIsRefused_nothingChangesAndNothingIsEmitted() {
        ProblemDetail changed = ProblemDetail.forStatus(HttpStatus.UNPROCESSABLE_ENTITY);
        changed.setTitle("ATTESTED_CONTENT_CHANGED");
        when(publishingSetApi.consumeSigned(anyString(), anyString(), anyString(), anyString(), anyList(), anyString()))
                .thenReturn(Either.left(changed));

        Either<ProblemDetail, ReportResponseDto> result = service.publish(ORG, "report-1", "set-1", "cer-1");

        assertThat(result.getLeft().getTitle()).isEqualTo("ATTESTED_CONTENT_CHANGED");
        assertThat(report.isLedgerDispatchApproved()).isFalse();
        verify(reportRepository, never()).save(any());
        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    void publish_alreadyPublished_neverReachesTheCeremony() {
        report.setLedgerDispatchApproved(true);

        Either<ProblemDetail, ReportResponseDto> result = service.publish(ORG, "report-1", "set-1", "cer-1");

        assertThat(result.isLeft()).isTrue();
        verify(publishingSetApi, never()).consumeSigned(anyString(), anyString(), anyString(), anyString(), anyList(), anyString());
    }

    @Test
    void withoutKeriAttestation_everyCallFailsCleanly() {
        when(apiProvider.getIfAvailable()).thenReturn(null);

        assertThat(service.prepare(ORG, "report-1").getLeft().getTitle()).isEqualTo(ReportAttestedPublishService.ATTESTATION_UNAVAILABLE);
        assertThat(service.publish(ORG, "report-1", "set-1", "cer-1").getLeft().getTitle())
                .isEqualTo(ReportAttestedPublishService.ATTESTATION_UNAVAILABLE);
        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    void prepare_withoutVleiConfigured_isRefusedBeforeASetIsCreated() {
        ProblemDetail notConfigured = ProblemDetail.forStatus(HttpStatus.CONFLICT);
        notConfigured.setTitle(ReportAttestationPolicyGuard.VLEI_NOT_CONFIGURED);
        when(policyGuard.checkVleiConfigured(ORG)).thenReturn(Optional.of(notConfigured));

        assertThat(service.prepare(ORG, "report-1").getLeft().getTitle())
                .isEqualTo(ReportAttestationPolicyGuard.VLEI_NOT_CONFIGURED);
        verify(publishingSetApi, never()).prepare(anyString(), anyString(), anyList(), anyString());
    }

    @Test
    void signingPolicy_returnsTheModeAndWhetherVleiIsConfigured() {
        when(publishingSetApi.signingPolicy(ORG, "REPORT"))
                .thenReturn(new PublishingSetApi.SigningPolicy(ORG, "REPORT", 2, AttestationMode.MANDATORY));

        AttestationPolicyView view = service.signingPolicy(ORG).get();

        assertThat(view.requiredSignatures()).isEqualTo(2);
        assertThat(view.attestationMode()).isEqualTo(AttestationMode.MANDATORY);
        assertThat(view.vleiConfigured()).isTrue();
    }

    @Test
    void signingPolicy_withoutKeriAttestation_answersTheDefaultAsUnconfigured() {
        when(apiProvider.getIfAvailable()).thenReturn(null);
        when(policyGuard.isVleiConfigured(ORG)).thenReturn(false);

        AttestationPolicyView view = service.signingPolicy(ORG).get();

        assertThat(view.attestationMode()).isEqualTo(AttestationMode.OPTIONAL);
        assertThat(view.requiredSignatures()).isEqualTo(1);
        assertThat(view.vleiConfigured()).isFalse();
    }

    @Test
    void updateSigningPolicy_mandatoryNeedsVleiConfigured() {
        ProblemDetail notConfigured = ProblemDetail.forStatus(HttpStatus.CONFLICT);
        notConfigured.setTitle(ReportAttestationPolicyGuard.VLEI_NOT_CONFIGURED);
        when(policyGuard.isVleiConfigured(ORG)).thenReturn(false);
        when(policyGuard.checkVleiConfigured(ORG)).thenReturn(Optional.of(notConfigured));

        assertThat(service.updateSigningPolicy(ORG, 1, AttestationMode.MANDATORY).getLeft().getTitle())
                .isEqualTo(ReportAttestationPolicyGuard.VLEI_NOT_CONFIGURED);
        verify(publishingSetApi, never()).updateSigningPolicy(anyString(), anyString(), anyInt(), any(), anyString());
    }

    @Test
    void updateSigningPolicy_optionalOrCountOnly_worksWithoutVlei() {
        when(policyGuard.isVleiConfigured(ORG)).thenReturn(false);
        when(publishingSetApi.updateSigningPolicy(ORG, "REPORT", 2, null, USER))
                .thenReturn(Either.right(new PublishingSetApi.SigningPolicy(ORG, "REPORT", 2, AttestationMode.OPTIONAL)));

        AttestationPolicyView view = service.updateSigningPolicy(ORG, 2, null).get();

        assertThat(view.requiredSignatures()).isEqualTo(2);
        assertThat(view.vleiConfigured()).isFalse();
    }

    @Test
    void retryBroadcast_failedReport_asksThePublisherToSendAgain() {
        report.setLedgerDispatchApproved(true);
        report.setLedgerDispatchStatus(LedgerDispatchStatus.FAILED);
        when(reportRepository.findByOrganisationIdAndId(ORG, "report-1")).thenReturn(Optional.of(report));

        assertThat(service.retryBroadcast(ORG, "report-1").isRight()).isTrue();

        ArgumentCaptor<Object> event = ArgumentCaptor.forClass(Object.class);
        verify(eventPublisher).publishEvent(event.capture());
        assertThat(event.getValue()).isInstanceOfSatisfying(RetryReportBroadcastEvent.class, retry -> {
            assertThat(retry.getOrganisationId()).isEqualTo(ORG);
            assertThat(retry.getReportId()).isEqualTo("report-1");
            assertThat(retry.getRequestedBy()).isEqualTo(USER);
        });
    }

    @Test
    void retryBroadcast_isRefusedUnlessTheBroadcastFailed() {
        report.setLedgerDispatchApproved(true);
        report.setLedgerDispatchStatus(LedgerDispatchStatus.FINALIZED);
        when(reportRepository.findByOrganisationIdAndId(ORG, "report-1")).thenReturn(Optional.of(report));

        assertThat(service.retryBroadcast(ORG, "report-1").getLeft().getTitle())
                .isEqualTo(ReportAttestedPublishService.REPORT_BROADCAST_NOT_FAILED);

        report.setLedgerDispatchApproved(false);
        report.setLedgerDispatchStatus(LedgerDispatchStatus.FAILED);
        assertThat(service.retryBroadcast(ORG, "report-1").getLeft().getTitle())
                .isEqualTo(ReportAttestedPublishService.REPORT_BROADCAST_NOT_FAILED);
        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    void retryBroadcast_unknownReport_isNotFound() {
        when(reportRepository.findByOrganisationIdAndId(ORG, "nope")).thenReturn(Optional.empty());

        assertThat(service.retryBroadcast(ORG, "nope").getLeft().getStatus()).isEqualTo(404);
    }

    @Test
    void lockGuard_blocksOnlyWhileASetIsAwaitingSignature() {
        ReportPublishingLockGuard guard = new ReportPublishingLockGuard(apiProvider);
        when(publishingSetApi.isLocked("REPORT", "report-1")).thenReturn(true);

        assertThat(guard.checkNotLocked("report-1")).get()
                .extracting(ProblemDetail::getTitle).isEqualTo(ReportPublishingLockGuard.REPORT_LOCKED_FOR_ATTESTATION);
        assertThat(guard.checkNotLocked("report-2")).isEmpty();

        when(apiProvider.getIfAvailable()).thenReturn(null);
        assertThat(guard.checkNotLocked("report-1")).isEmpty();
    }

    @Test
    void publish_afterTheServerAlreadyPublishedIt_answersSuccessWithoutConsumingAgain() {
        report.setLedgerDispatchApproved(true);
        when(reportRepository.findByOrganisationIdAndId(ORG, "report-1")).thenReturn(Optional.of(report));
        when(publishingSetApi.get(ORG, "set-1")).thenReturn(Either.right(new PreparedPublishingSet(
                "set-1", "REPORT", List.of("report-1"), 1, 1, "Eroot", PublishingSetState.SIGNED, java.time.LocalDateTime.now(),
                "user-1", 1, List.of(), null, null)));

        Either<ProblemDetail, ReportResponseDto> result = service.publish(ORG, "report-1", "set-1", "cer-1");

        assertThat(result.isRight()).isTrue();
        verify(publishingSetApi, never()).consumeSigned(anyString(), anyString(), anyString(), anyString(), anyList(), anyString());
        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    void reportModule_publishSigned_marksPublishedAndEmitsTheBatch() {
        ReportPublishingSetModule module = new ReportPublishingSetModule(reportRepository,
                mock(org.cardanofoundation.lob.app.organisation.OrganisationPublicApiIF.class),
                new ReportAttestedPublisher(reportRepository, mock(AuthenticationUserService.class), eventPublisher),
                allowAll());

        assertThat(module.publishSigned(ORG, List.of("report-1"), List.of(batch), USER).isRight()).isTrue();

        assertThat(report.isLedgerDispatchApproved()).isTrue();
        ArgumentCaptor<PublishReportEvent> event = ArgumentCaptor.forClass(PublishReportEvent.class);
        verify(eventPublisher).publishEvent(event.capture());
        assertThat(event.getValue().getAttestation()).isEqualTo(batch);
    }

    @Test
    void reportModule_publishSigned_refusesAnAlreadyPublishedReport() {
        report.setLedgerDispatchApproved(true);
        ReportPublishingSetModule module = new ReportPublishingSetModule(reportRepository,
                mock(org.cardanofoundation.lob.app.organisation.OrganisationPublicApiIF.class),
                new ReportAttestedPublisher(reportRepository, mock(AuthenticationUserService.class), eventPublisher),
                allowAll());

        assertThat(module.publishSigned(ORG, List.of("report-1"), List.of(batch), USER).getLeft().getTitle())
                .isEqualTo("REPORT_ALREADY_PUBLISHED");
        verify(eventPublisher, never()).publishEvent(any());
    }

    private static org.cardanofoundation.lob.app.support.security.access.PermissionChecker allowAll() {
        var permissions = mock(org.cardanofoundation.lob.app.support.security.access.PermissionChecker.class);
        when(permissions.can(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString())).thenReturn(true);
        return permissions;
    }
}
