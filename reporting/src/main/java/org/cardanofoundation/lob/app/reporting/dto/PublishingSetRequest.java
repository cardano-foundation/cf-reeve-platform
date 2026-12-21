package org.cardanofoundation.lob.app.reporting.dto;

import jakarta.validation.constraints.NotBlank;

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
@Schema(description = "Identifies a publishing set")
public class PublishingSetRequest extends BaseRequest {

    @NotBlank
    @Schema(description = "Publishing set id: the setId returned by the prepare call",
            example = "538318d0-31fd-4f63-9cf3-9011dd87ea6b", required = true)
    private String publishingSetId;
}
