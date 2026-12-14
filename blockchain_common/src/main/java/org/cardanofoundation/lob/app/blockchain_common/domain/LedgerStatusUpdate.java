package org.cardanofoundation.lob.app.blockchain_common.domain;

import java.util.Set;

import javax.annotation.Nullable;

import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;

/**
 * Blockchain-dispatch status of a single published item (transaction, report or spending event). Consolidates the
 * previously duplicated {@code TxStatusUpdate} / {@code ReportStatusUpdate} / {@code SpendingEventStatusUpdate}.
 */
@Getter
@Setter
@NoArgsConstructor
@ToString
public class LedgerStatusUpdate {

    /** Id of the published item (transaction id / report id / spending event id). */
    private String id;

    private LedgerDispatchStatus status;

    /** Why the dispatch failed; null when it did not fail. */
    @Nullable
    private String ledgerDispatchStatusErrorReason;

    private Set<BlockchainReceipt> blockchainReceipts = Set.of();

    /**
     * LOB-2534: when the item went on-chain as several transactions (an attested report: the report and one per
     * co-signer), each transaction with its signer and block. Empty for everything else.
     */
    private Set<AttestationTransaction> transactions = Set.of();

    public LedgerStatusUpdate(String id, LedgerDispatchStatus status, @Nullable String ledgerDispatchStatusErrorReason,
                              Set<BlockchainReceipt> blockchainReceipts) {
        this.id = id;
        this.status = status;
        this.ledgerDispatchStatusErrorReason = ledgerDispatchStatusErrorReason;
        this.blockchainReceipts = blockchainReceipts;
    }

}
