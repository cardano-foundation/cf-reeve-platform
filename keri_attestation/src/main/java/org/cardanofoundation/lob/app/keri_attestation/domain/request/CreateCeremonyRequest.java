package org.cardanofoundation.lob.app.keri_attestation.domain.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * Body of {@code POST /ceremonies}. Not a {@code BaseRequest} subclass — see
 * {@link ResolveOobiRequest}'s javadoc.
 */
@Getter
@Setter
@NoArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class CreateCeremonyRequest {

    @Schema(description = "Identifies which AttestationTargetProvider owns this ceremony: PUBLISHING_SET to attest "
            + "a report, DOCUMENT to attest a document", example = "PUBLISHING_SET")
    @NotBlank
    @Size(max = 64)
    private String targetType;

    @Schema(description = "The target's own id, meaningful only to its AttestationTargetProvider. "
            + "For PUBLISHING_SET, the setId returned by attested-publish/prepare",
            example = "538318d0-31fd-4f63-9cf3-9011dd87ea6b")
    @NotBlank
    private String targetId;
}
