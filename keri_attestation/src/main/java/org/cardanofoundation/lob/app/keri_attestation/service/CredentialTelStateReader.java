package org.cardanofoundation.lob.app.keri_attestation.service;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;

import javax.annotation.Nullable;

/**
 * Reads a credential's CURRENT issuance state from the issuer's own transaction event log, rather
 * than from whatever a presenter chose to hand over.
 *
 * <p>This is the difference between "the stream I was given contains an {@code iss} and no
 * {@code rev}" and "the issuer's registry says this credential is issued right now". A stream captured
 * before a revocation still satisfies the first and is exactly what an attacker replays; only the
 * second can see the later {@code rev}, because the presenter is not the one being asked.
 *
 * <p>An interface rather than a direct client call so the validator can be tested without a KERI agent
 * — and so the fail-closed behaviour on {@link TelStatus#UNKNOWN} is exercised as a real case rather
 * than as an error path nobody drives.
 */
public interface CredentialTelStateReader {

    enum TelStatus {
        /** The registry says this credential is currently issued ({@code iss} or {@code bis}). */
        ISSUED,
        /** The registry says it has been revoked ({@code rev} or {@code brv}). Terminal. */
        REVOKED,
        /**
         * No answer could be obtained: the registry is unknown to our agent, unreachable, or returned
         * something unrecognised. Callers must treat this as a rejection — an unanswerable question
         * about revocation is not a "no".
         */
        UNKNOWN
    }

    /**
     * @param registryId     the credential's {@code ri} — the issuer's registry.
     * @param credentialSaid the credential's own SAID.
     * @return the credential's current state, never {@code null}. Implementations must return
     *         {@link TelStatus#UNKNOWN} rather than throwing.
     */
    TelStatus statusOf(String registryId, String credentialSaid);

    /**
     * The state plus when the registry recorded it (so the UI can say "revoked on [date]"). Readers that can't
     * date the event return {@code null} for {@link TelState#since()}.
     */
    default TelState stateOf(String registryId, String credentialSaid) {
        return new TelState(statusOf(registryId, credentialSaid), null);
    }

    /**
     * A KERI event's {@code dt} (ISO-8601 with offset, e.g. {@code 2026-12-01T10:15:30.123456+00:00}) as UTC, or
     * {@code null} when it's missing or unreadable: a date is only shown to the user, never decided on.
     */
    @Nullable
    static LocalDateTime parseKeriDateTime(@Nullable Object dt) {
        if (!(dt instanceof String text) || text.isBlank()) {
            return null;
        }
        try {
            return OffsetDateTime.parse(text).withOffsetSameInstant(ZoneOffset.UTC).toLocalDateTime();
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    /** @param since UTC time of the registry event behind {@code status}, when known. */
    record TelState(TelStatus status, @Nullable LocalDateTime since) {
    }
}
