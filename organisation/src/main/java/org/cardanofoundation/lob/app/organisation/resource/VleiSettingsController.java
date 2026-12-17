package org.cardanofoundation.lob.app.organisation.resource;

import static org.springframework.http.MediaType.APPLICATION_JSON_VALUE;

import lombok.RequiredArgsConstructor;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;

import org.cardanofoundation.lob.app.organisation.domain.request.VleiSettingsUpdate;
import org.cardanofoundation.lob.app.organisation.domain.view.VleiSettingsView;
import org.cardanofoundation.lob.app.organisation.service.VleiSettingsService;
import org.cardanofoundation.lob.app.support.security.KeycloakSecurityHelper;

/**
 * Organisation-level vLEI settings (LOB-2506). Gated by attestation_settings (LOB-2511), not by
 * organization_details: switching off a compliance control is an admin-only decision.
 */
@RestController
@ConditionalOnProperty(name = "lob.organisation.enabled", havingValue = "true", matchIfMissing = false)
@RequestMapping("/api/v1")
@Tag(name = "vLEI Settings", description = "Per-organisation vLEI attestation settings")
@CrossOrigin(origins = "http://localhost:3000")
@RequiredArgsConstructor
public class VleiSettingsController {

    private final VleiSettingsService vleiSettingsService;
    private final KeycloakSecurityHelper keycloakSecurityHelper;

    @Operation(description = "The organisation's vLEI settings (LEI).",
            responses = {
                    @ApiResponse(responseCode = "200", content =
                            {@Content(mediaType = MediaType.APPLICATION_JSON_VALUE, schema = @Schema(implementation = VleiSettingsView.class))})
            })
    @GetMapping(value = "/organisations/{orgId}/vlei-settings", produces = APPLICATION_JSON_VALUE)
    @PreAuthorize("@permissions.can(#orgId, 'attestation_settings', 'view')")
    public ResponseEntity<Object> get(@PathVariable("orgId") @Parameter(example = "75f95560c1d883ee7628993da5adf725a5d97a13929fd4f477be0faf5020ca94") String orgId) {
        if (!keycloakSecurityHelper.canUserAccessOrg(orgId)) {
            return forbidden(orgId);
        }

        return vleiSettingsService.get(orgId)
                .<ResponseEntity<Object>>fold(problem -> ResponseEntity.status(problem.getStatus()).body(problem), ResponseEntity::ok);
    }

    @Operation(description = "Set or clear the organisation's LEI.",
            responses = {
                    @ApiResponse(responseCode = "200", content =
                            {@Content(mediaType = MediaType.APPLICATION_JSON_VALUE, schema = @Schema(implementation = VleiSettingsView.class))}),
                    @ApiResponse(responseCode = "400", description = "INVALID_LEI", content =
                            {@Content(mediaType = MediaType.APPLICATION_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class))})
            })
    @PutMapping(value = "/organisations/{orgId}/vlei-settings", produces = APPLICATION_JSON_VALUE, consumes = APPLICATION_JSON_VALUE)
    @PreAuthorize("@permissions.can(#orgId, 'attestation_settings', 'edit')")
    public ResponseEntity<Object> update(@PathVariable("orgId") @Parameter(example = "75f95560c1d883ee7628993da5adf725a5d97a13929fd4f477be0faf5020ca94") String orgId, @RequestBody VleiSettingsUpdate body) {
        if (!keycloakSecurityHelper.canUserAccessOrg(orgId)) {
            return forbidden(orgId);
        }

        return vleiSettingsService.update(orgId, body)
                .<ResponseEntity<Object>>fold(problem -> ResponseEntity.status(problem.getStatus()).body(problem), ResponseEntity::ok);
    }

    private ResponseEntity<Object> forbidden(String orgId) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.FORBIDDEN,
                "User cannot access organisation %s".formatted(orgId));
        problem.setTitle("ORGANISATION_ACCESS_DENIED");

        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(problem);
    }

}
