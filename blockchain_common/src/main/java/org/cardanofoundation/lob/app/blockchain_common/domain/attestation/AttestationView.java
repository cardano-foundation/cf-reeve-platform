package org.cardanofoundation.lob.app.blockchain_common.domain.attestation;

import java.time.LocalDateTime;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * Attestation of a published record (LOB-2534). List responses carry the summary fields only ({@code state},
 * signature counts, organisation name); the record's detail response also carries the organisation's LEI and every
 * signer with the transaction and block their attestation is in. Generic: reports use it now, events and ledger
 * batches can reuse it as is.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record AttestationView(
        AttestationState state,
        String module,
        String title,
        int signatures,
        int requiredSignatures,
        String organisationName,
        String organisationLei,
        List<Signer> signers) {

    public static AttestationView unattested() {
        return new AttestationView(AttestationState.UNATTESTED, null, null, 0, 0, null, null, null);
    }

    /** One signer. {@code txHash}, block height and time are null until their transaction is on-chain. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Signer(
            String name,
            String aid,
            String credentialType,
            LocalDateTime signedAt,
            String txHash,
            Long blockHeight,
            LocalDateTime blockTime) {
    }
}
