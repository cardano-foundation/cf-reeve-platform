package org.cardanofoundation.lob.app.blockchain_common.domain.attestation;

/** Attestation state of a published record (LOB-2534), shared by reports and, later, events and ledger batches. */
public enum AttestationState {
    /** Published through a set that every required signer signed. */
    ATTESTED,
    /** Waiting for (more) vLEI signatures. */
    PENDING_SIGNATURES,
    /** Not attested: published the plain way, or never sent for signing. */
    UNATTESTED
}
