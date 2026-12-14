package org.cardanofoundation.lob.app.reporting.service.attestation;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

import lombok.RequiredArgsConstructor;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import org.cardanofoundation.lob.app.blockchain_common.domain.attestation.AttestationState;
import org.cardanofoundation.lob.app.blockchain_common.domain.attestation.AttestationView;
import org.cardanofoundation.lob.app.blockchain_common.service_assistance.ReportManifest;
import org.cardanofoundation.lob.app.keri_attestation.publishing_set.PreparedPublishingSet;
import org.cardanofoundation.lob.app.keri_attestation.publishing_set.PublishingSetApi;
import org.cardanofoundation.lob.app.keri_attestation.publishing_set.PublishingSetApi.RecordSigning;
import org.cardanofoundation.lob.app.keri_attestation.publishing_set.PublishingSetState;
import org.cardanofoundation.lob.app.organisation.OrganisationPublicApiIF;
import org.cardanofoundation.lob.app.organisation.domain.entity.Organisation;
import org.cardanofoundation.lob.app.reporting.model.entity.ReportAttestationTransactionEntity;
import org.cardanofoundation.lob.app.reporting.model.entity.ReportEntity;
import org.cardanofoundation.lob.app.reporting.repository.ReportAttestationTransactionRepository;

/**
 * The attestation block of a report (LOB-2534). Lists get the state and signature counts for every report with a
 * fixed number of queries; a report's detail also gets the organisation's LEI and each signer with the transaction
 * and block their attestation is in. Reports that were never attested, or published the plain way, are UNATTESTED.
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class ReportAttestationViewService {

    private final ObjectProvider<PublishingSetApi> publishingSetApi;
    private final OrganisationPublicApiIF organisationPublicApi;
    private final ReportAttestationTransactionRepository transactionRepository;

    /** The summary for each report, keyed by report id. */
    public Map<String, AttestationView> summaries(String organisationId, Collection<ReportEntity> reports) {
        Map<String, RecordSigning> signing = signing(organisationId, reports.stream().map(ReportEntity::getId).toList());
        String organisationName = signing.isEmpty() ? null : organisation(organisationId).map(Organisation::getName).orElse(null);

        Map<String, AttestationView> views = new LinkedHashMap<>();
        reports.forEach(report -> views.put(report.getId(),
                summary(Optional.ofNullable(signing.get(report.getId())), organisationName)));

        return views;
    }

    /** The full block for one report: summary, organisation LEI, and every signer with their transaction. */
    public AttestationView details(String organisationId, ReportEntity report) {
        Optional<RecordSigning> signing = Optional.ofNullable(signing(organisationId, List.of(report.getId())).get(report.getId()));
        if (signing.isEmpty() || state(signing.get()) == AttestationState.UNATTESTED) {
            return AttestationView.unattested();
        }
        Optional<Organisation> organisation = organisation(organisationId);
        Map<String, ReportAttestationTransactionEntity> transactions = transactionRepository.findByReportId(report.getId())
                .stream().collect(Collectors.toMap(ReportAttestationTransactionEntity::getSignerAid, Function.identity()));

        List<AttestationView.Signer> signers = signing.get().signatures().stream()
                .map(signature -> signer(signature, Optional.ofNullable(transactions.get(signature.aid()))))
                .toList();

        return new AttestationView(state(signing.get()), ReportManifest.MODULE, report.getName(),
                signing.get().signatures().size(), signing.get().requiredSignatures(),
                organisation.map(Organisation::getName).orElse(null),
                organisation.flatMap(Organisation::getLeiOptional).orElse(null),
                signers);
    }

    private static AttestationView summary(Optional<RecordSigning> signing, String organisationName) {
        if (signing.isEmpty() || state(signing.get()) == AttestationState.UNATTESTED) {
            return AttestationView.unattested();
        }

        return new AttestationView(state(signing.get()), null, null, signing.get().signatures().size(),
                signing.get().requiredSignatures(), organisationName, null, null);
    }

    static AttestationState state(RecordSigning signing) {
        if (signing.state() == PublishingSetState.SIGNED) {
            return AttestationState.ATTESTED;
        }
        boolean open = signing.state() == PublishingSetState.PREPARED || signing.state() == PublishingSetState.PENDING_SIGNATURES;
        if (open && signing.expiresAt() != null && signing.expiresAt().isAfter(LocalDateTime.now())) {
            return AttestationState.PENDING_SIGNATURES;
        }

        return AttestationState.UNATTESTED;
    }

    private static AttestationView.Signer signer(PreparedPublishingSet.Signature signature,
                                                 Optional<ReportAttestationTransactionEntity> transaction) {
        return new AttestationView.Signer(
                Optional.ofNullable(signature.signerName()).orElse(signature.userId()),
                signature.aid(),
                signature.credentialType(),
                signature.signedAt(),
                transaction.map(ReportAttestationTransactionEntity::getTxHash).orElse(null),
                transaction.map(ReportAttestationTransactionEntity::getBlockHeight).orElse(null),
                transaction.map(ReportAttestationTransactionEntity::getBlockTime).orElse(null));
    }

    private Map<String, RecordSigning> signing(String organisationId, List<String> reportIds) {
        PublishingSetApi api = publishingSetApi.getIfAvailable();
        if (api == null || reportIds.isEmpty()) {
            return Map.of();
        }

        return api.latestSigning(organisationId, ReportManifest.MODULE, reportIds);
    }

    private Optional<Organisation> organisation(String organisationId) {
        return organisationPublicApi.findByOrganisationId(organisationId);
    }

}
