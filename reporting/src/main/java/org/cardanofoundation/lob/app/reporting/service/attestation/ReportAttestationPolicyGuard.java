package org.cardanofoundation.lob.app.reporting.service.attestation;

import java.util.Optional;

import lombok.RequiredArgsConstructor;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Component;

import org.cardanofoundation.lob.app.blockchain_common.service_assistance.ReportManifest;
import org.cardanofoundation.lob.app.keri_attestation.publishing_set.AttestationMode;
import org.cardanofoundation.lob.app.keri_attestation.publishing_set.PublishingSetApi;
import org.cardanofoundation.lob.app.organisation.OrganisationPublicApiIF;
import org.cardanofoundation.lob.app.organisation.domain.entity.Organisation;

/**
 * The organisation's attestation policy for Reports (LOB-2506). With keri_attestation disabled there is no
 * policy: attestation isn't available, and plain publishing is always allowed.
 */
@Component
@RequiredArgsConstructor
public class ReportAttestationPolicyGuard {

    public static final String REPORT_ATTESTATION_REQUIRED = "REPORT_ATTESTATION_REQUIRED";
    public static final String VLEI_NOT_CONFIGURED = "VLEI_NOT_CONFIGURED";

    private final ObjectProvider<PublishingSetApi> publishingSetApi;
    private final OrganisationPublicApiIF organisationPublicApi;

    /** A plain (unattested) publish is refused when the organisation made attestation mandatory for Reports. */
    public Optional<ProblemDetail> checkPlainPublishAllowed(String organisationId) {
        PublishingSetApi api = publishingSetApi.getIfAvailable();
        if (api == null || api.signingPolicy(organisationId, ReportManifest.MODULE).attestationMode() != AttestationMode.MANDATORY) {
            return Optional.empty();
        }
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT,
                "Organisation %s requires vLEI attestation for reports: use Publish & Attest.".formatted(organisationId));
        problem.setTitle(REPORT_ATTESTATION_REQUIRED);

        return Optional.of(problem);
    }

    /**
     * vLEI is configured when attestation is available and the organisation has an LEI. Accepted signing roles
     * join this check with signer validation (LOB-2502).
     */
    public boolean isVleiConfigured(String organisationId) {
        return publishingSetApi.getIfAvailable() != null
                && organisationPublicApi.findByOrganisationId(organisationId)
                        .flatMap(Organisation::getLeiOptional)
                        .isPresent();
    }

    public Optional<ProblemDetail> checkVleiConfigured(String organisationId) {
        if (isVleiConfigured(organisationId)) {
            return Optional.empty();
        }
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT,
                "vLEI isn't configured for organisation %s: an admin needs to set its LEI first.".formatted(organisationId));
        problem.setTitle(VLEI_NOT_CONFIGURED);

        return Optional.of(problem);
    }

}
