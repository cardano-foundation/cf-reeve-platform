package org.cardanofoundation.lob.app.organisation.domain.view;

import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;

/** The organisation-level vLEI settings. The per-module attestation policy lives with each module. */
@Getter
@AllArgsConstructor
@NoArgsConstructor
public class VleiSettingsView {

    /** ISO 17442 LEI, or null when not set. */
    private String lei;

}
