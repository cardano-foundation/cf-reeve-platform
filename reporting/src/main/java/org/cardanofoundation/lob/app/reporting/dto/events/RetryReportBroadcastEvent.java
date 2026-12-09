package org.cardanofoundation.lob.app.reporting.dto.events;

import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;

/**
 * LOB-2526 "Retry Broadcast": asks the blockchain publisher to send again the transactions of a published report
 * that ended in ERROR, with the same signed data. Nothing about the report changes and nobody signs again.
 */
@Getter
@Setter
@ToString
@NoArgsConstructor
@AllArgsConstructor
public class RetryReportBroadcastEvent {

    private String organisationId;

    private String reportId;

    private String requestedBy;

}
