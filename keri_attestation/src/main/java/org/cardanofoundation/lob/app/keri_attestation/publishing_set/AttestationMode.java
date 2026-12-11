package org.cardanofoundation.lob.app.keri_attestation.publishing_set;

/**
 * Whether an organisation must attest a module's records with vLEI (LOB-2506). OPTIONAL is the default and
 * keeps today's behaviour; MANDATORY makes the module refuse a plain, unattested publish.
 */
public enum AttestationMode {
    OPTIONAL,
    MANDATORY
}
