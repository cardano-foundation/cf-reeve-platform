package org.cardanofoundation.lob.app.blockchain_common.domain;

import java.time.LocalDateTime;

import lombok.AllArgsConstructor;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;

/**
 * One Cardano transaction of an attested record (LOB-2534): whose signature it carries and where it landed.
 * Block height and time stay null until the transaction is on-chain.
 */
@Getter
@Setter
@ToString
@EqualsAndHashCode
@NoArgsConstructor
@AllArgsConstructor
public class AttestationTransaction {

    /** The signer's wallet identifier (AID) whose attestation this transaction carries. */
    private String signerAid;

    private String txHash;

    private Long blockHeight;

    /** Block time, UTC. */
    private LocalDateTime blockTime;

    private LedgerDispatchStatus status;

}
