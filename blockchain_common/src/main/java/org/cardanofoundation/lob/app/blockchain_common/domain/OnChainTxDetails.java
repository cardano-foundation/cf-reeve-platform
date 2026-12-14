package org.cardanofoundation.lob.app.blockchain_common.domain;

import lombok.*;

@AllArgsConstructor
@Getter
@Setter
@NoArgsConstructor
@Builder
@ToString
public class OnChainTxDetails {

    /** Block number the transaction is in. Null from an older follower (LOB-2526). */
    private Long blockHeight;

    /** Block time, seconds since the epoch. Null from an older follower (LOB-2526). */
    private Long blockTime;


    private String transactionHash;
    private String blockHash;
    private long absoluteSlot;
    private long slotConfirmations; // number of slots since the transaction was included in a block
    private FinalityScore finalityScore;
    private CardanoNetwork network;

}
