package org.cardanofoundation.lob.app.reporting.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import org.cardanofoundation.lob.app.keri_attestation.publishing_set.AttestationMode;

/**
 * Everything the report publish modal needs to pick its state (LOB-2506): Mandatory or Optional attestation,
 * or Unconfigured when vLEI isn't set up, plus how many signatures a report needs (LOB-2574).
 */
@Schema(description = "The organisation's attestation policy for reports")
public record AttestationPolicyView(
        String organisationId,
        String module,
        @Schema(description = "Signatures required before an attested report is published", example = "1")
        int requiredSignatures,
        @Schema(description = "OPTIONAL (default) or MANDATORY")
        AttestationMode attestationMode,
        @Schema(description = "False when vLEI attestation isn't available or the organisation has no LEI")
        boolean vleiConfigured) {
}
