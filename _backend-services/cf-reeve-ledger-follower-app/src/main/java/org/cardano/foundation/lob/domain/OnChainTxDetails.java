package org.cardano.foundation.lob.domain;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;

@AllArgsConstructor
@Getter
@Builder
public class OnChainTxDetails {

    private String transactionHash;

    /** Block number the transaction is in (LOB-2526). */
    private Long blockHeight;

    /** Block time, seconds since the epoch (LOB-2526). */
    private Long blockTime;
    private String blockHash;
    private long absoluteSlot;
    private long slotConfirmations; // number of slots since the transaction was included in a block
    private FinalityScore finalityScore;
    private CardanoNetwork network;

}
