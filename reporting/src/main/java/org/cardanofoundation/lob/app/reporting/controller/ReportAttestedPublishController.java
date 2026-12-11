package org.cardanofoundation.lob.app.reporting.controller;

import static org.springframework.http.MediaType.APPLICATION_JSON_VALUE;

import jakarta.validation.Valid;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import io.vavr.control.Either;

import org.cardanofoundation.lob.app.reporting.dto.AttestedPublishReportRequest;
import org.cardanofoundation.lob.app.reporting.dto.PublishingSetRequest;
import org.cardanofoundation.lob.app.reporting.dto.ReportIdRequest;
import org.cardanofoundation.lob.app.reporting.dto.SigningPolicyRequest;
import org.cardanofoundation.lob.app.reporting.service.attestation.ReportAttestedPublishService;

/**
 * Publish &amp; Attest for reports (vLEI epic, phase 1). The wallet ceremony in between runs on the existing
 * {@code /api/v1/keri-attestation} endpoints with {@code targetType = "PUBLISHING_SET"} and
 * {@code targetId = publishingSetId}.
 *
 * <p>Gated by {@code reports:attest}: publishing a report with its vLEI attestation. The wallet endpoints it relies
 * on need {@code vlei_wallet:use}.
 */
@RestController
@RequestMapping("/api/v1/reporting/reports/attested-publish")
@RequiredArgsConstructor
@Slf4j
@Tag(name = "Reports - vLEI attested publish", description = "Publish a report with a vLEI attestation")
public class ReportAttestedPublishController {

    private final ReportAttestedPublishService attestedPublishService;

    @Operation(summary = "Prepare: lock the report, freeze its on-chain metadata and return the root to sign")
    @PostMapping(value = "/prepare", produces = APPLICATION_JSON_VALUE, consumes = APPLICATION_JSON_VALUE)
    @PreAuthorize("@permissions.can(#request?.organisationId, 'reports', 'attest')")
    public ResponseEntity<Object> prepare(@Valid @RequestBody ReportIdRequest request) {
        log.debug("POST attested-publish/prepare - Org: {}, Report: {}", request.getOrganisationId(), request.getReportId());

        return respond(attestedPublishService.prepare(request.getOrganisationId(), request.getReportId()), HttpStatus.CREATED);
    }

    @Operation(summary = "Retry Broadcast: send again the report's transactions that failed, with the same signed data (no new signatures)")
    @PostMapping(value = "/retry-broadcast", produces = APPLICATION_JSON_VALUE, consumes = APPLICATION_JSON_VALUE)
    @PreAuthorize("@permissions.can(#request?.organisationId, 'reports', 'attest')")
    public ResponseEntity<Object> retryBroadcast(@Valid @RequestBody ReportIdRequest request) {
        log.debug("POST attested-publish/retry-broadcast - Org: {}, Report: {}", request.getOrganisationId(), request.getReportId());

        return respond(attestedPublishService.retryBroadcast(request.getOrganisationId(), request.getReportId()), HttpStatus.ACCEPTED);
    }

    @Operation(summary = "Get a publishing set")
    @GetMapping(value = "/{publishingSetId}", produces = APPLICATION_JSON_VALUE)
    @PreAuthorize("@permissions.can(#organisationId, 'reports', 'attest')")
    public ResponseEntity<Object> get(@PathVariable String publishingSetId,
                                 @RequestParam("organisationId") String organisationId) {
        return respond(attestedPublishService.get(organisationId, publishingSetId), HttpStatus.OK);
    }

    @Operation(summary = "Cancel before signing: the report is unlocked, unchanged")
    @PostMapping(value = "/release", produces = APPLICATION_JSON_VALUE, consumes = APPLICATION_JSON_VALUE)
    @PreAuthorize("@permissions.can(#request?.organisationId, 'reports', 'attest')")
    public ResponseEntity<Object> release(@Valid @RequestBody PublishingSetRequest request) {
        return respond(attestedPublishService.release(request.getOrganisationId(), request.getPublishingSetId()), HttpStatus.OK);
    }

    @Operation(summary = "Publish the report with the attestation of its signed publishing set")
    @PostMapping(value = "/publish", produces = APPLICATION_JSON_VALUE, consumes = APPLICATION_JSON_VALUE)
    @PreAuthorize("@permissions.can(#request?.organisationId, 'reports', 'attest')")
    public ResponseEntity<Object> publish(@Valid @RequestBody AttestedPublishReportRequest request) {
        log.debug("POST attested-publish/publish - Org: {}, Report: {}, Set: {}", request.getOrganisationId(),
                request.getReportId(), request.getPublishingSetId());

        return respond(attestedPublishService.publish(request.getOrganisationId(), request.getReportId(),
                request.getPublishingSetId(), request.getAttestationCeremonyId()), HttpStatus.CREATED);
    }

    @Operation(summary = "Multi-signature: reports waiting for the current user's co-signature")
    @GetMapping(value = "/pending-signatures", produces = APPLICATION_JSON_VALUE)
    @PreAuthorize("@permissions.can(#organisationId, 'reports', 'attest')")
    public ResponseEntity<Object> pendingSignatures(@RequestParam("organisationId") String organisationId) {
        return respond(attestedPublishService.pendingSignatures(organisationId), HttpStatus.OK);
    }

    @Operation(summary = "Multi-signature: a co-signer rejects; the session ends and the report is unlocked")
    @PostMapping(value = "/reject", produces = APPLICATION_JSON_VALUE, consumes = APPLICATION_JSON_VALUE)
    @PreAuthorize("@permissions.can(#request?.organisationId, 'reports', 'attest')")
    public ResponseEntity<Object> reject(@Valid @RequestBody PublishingSetRequest request) {
        return respond(attestedPublishService.reject(request.getOrganisationId(), request.getPublishingSetId()), HttpStatus.OK);
    }

    @Operation(summary = "Attestation policy for reports: required signatures, Mandatory/Optional, and whether vLEI is configured")
    @GetMapping(value = "/signing-policy", produces = APPLICATION_JSON_VALUE)
    @PreAuthorize("@permissions.can(#organisationId, 'attestation_settings', 'view')")
    public ResponseEntity<Object> signingPolicy(@RequestParam("organisationId") String organisationId) {
        return respond(attestedPublishService.signingPolicy(organisationId), HttpStatus.OK);
    }

    @Operation(summary = "Set the reports attestation policy: required signatures and Mandatory/Optional (organisation admin)")
    @PutMapping(value = "/signing-policy", produces = APPLICATION_JSON_VALUE, consumes = APPLICATION_JSON_VALUE)
    @PreAuthorize("@permissions.can(#request?.organisationId, 'attestation_settings', 'edit')")
    public ResponseEntity<Object> updateSigningPolicy(@Valid @RequestBody SigningPolicyRequest request) {
        return respond(attestedPublishService.updateSigningPolicy(request.getOrganisationId(),
                request.getRequiredSignatures(), request.getAttestationMode()), HttpStatus.OK);
    }

    private static ResponseEntity<Object> respond(Either<ProblemDetail, ?> result, HttpStatus success) {
        if (result.isLeft()) {
            return ResponseEntity.status(result.getLeft().getStatus()).body(result.getLeft());
        }
        return ResponseEntity.status(success).body(result.get());
    }
}
