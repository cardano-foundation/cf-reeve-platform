package org.cardanofoundation.lob.app.organisation.domain.request;

import javax.annotation.Nullable;

import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import io.swagger.v3.oas.annotations.media.Schema;

@Getter
@Setter
@AllArgsConstructor
@NoArgsConstructor
public class VleiSettingsUpdate {

    @Nullable
    @Schema(example = "5493001KJTIIGC8Y1R12", description = "ISO 17442 LEI. Empty or null clears it.")
    private String lei;

}
