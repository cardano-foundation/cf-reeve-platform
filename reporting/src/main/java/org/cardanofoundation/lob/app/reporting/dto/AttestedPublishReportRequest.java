package org.cardanofoundation.lob.app.reporting.dto;

import jakarta.validation.constraints.NotBlank;

import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.experimental.SuperBuilder;

import io.swagger.v3.oas.annotations.media.Schema;

@Getter
@Setter
@SuperBuilder
@NoArgsConstructor
@AllArgsConstructor
@Schema(description = "Publish a report with the vLEI attestation of a signed publishing set")
public class AttestedPublishReportRequest extends ReportIdRequest {

    @NotBlank
    @Schema(description = "Publishing set returned by the prepare call", required = true)
    private String publishingSetId;

    @NotBlank
    @Schema(description = "KERI ceremony (target PUBLISHING_SET/<publishingSetId>) that reached ATTEST_ANCHORED", required = true)
    private String attestationCeremonyId;
}
