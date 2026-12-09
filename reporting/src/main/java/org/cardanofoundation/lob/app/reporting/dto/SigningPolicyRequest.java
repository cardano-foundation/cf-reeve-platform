package org.cardanofoundation.lob.app.reporting.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.experimental.SuperBuilder;

import io.swagger.v3.oas.annotations.media.Schema;

import org.cardanofoundation.lob.app.support.spring_web.BaseRequest;

@Getter
@Setter
@SuperBuilder
@NoArgsConstructor
@AllArgsConstructor
@Schema(description = "The organisation's signing rule for attested report publishing")
public class SigningPolicyRequest extends BaseRequest {

    @Min(1)
    @Max(10)
    @Schema(description = "Signatures required before an attested report is published (1 = single signer)",
            example = "2", required = true)
    private int requiredSignatures;
}
