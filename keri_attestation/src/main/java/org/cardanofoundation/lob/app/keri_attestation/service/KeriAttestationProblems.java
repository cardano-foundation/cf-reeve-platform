package org.cardanofoundation.lob.app.keri_attestation.service;

import java.time.LocalDateTime;

import javax.annotation.Nullable;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;

/**
 * Problem-detail titles and factories for the {@code keri_attestation} module, styled after
 * document_vault's {@code VaultProblems}: a flat set of title constants plus a handful of generic
 * status-shaped factories that callers compose with a title and a human-readable detail. Titles
 * beyond the ones {@link CeremonyService} itself raises (e.g. {@link #KERI_WALLET_TIMEOUT}) are
 * reserved here for the KERI-wallet-interaction services added in later tasks, so every consumer
 * shares one canonical vocabulary of problem titles.
 */
public final class KeriAttestationProblems {

    public static final String CEREMONY_NOT_FOUND = "CEREMONY_NOT_FOUND";
    public static final String CEREMONY_FORBIDDEN = "CEREMONY_FORBIDDEN";
    public static final String CEREMONY_INVALID_STATE = "CEREMONY_INVALID_STATE";
    public static final String CEREMONY_EXPIRED = "CEREMONY_EXPIRED";
    public static final String CEREMONY_LIMIT_REACHED = "CEREMONY_LIMIT_REACHED";
    public static final String STEP_COOLDOWN = "STEP_COOLDOWN";
    public static final String IDENTITY_NOT_LINKED = "IDENTITY_NOT_LINKED";
    public static final String IDENTITY_RELINKED = "IDENTITY_RELINKED";
    /** {@code KeriOobiService#resetIdentity} failed every one of the caller's still-open ceremonies
     *  when the caller fully unlinked their identity (a superset of {@link #IDENTITY_RELINKED}'s
     *  invalidation: the identity link row itself is deleted outright, not just re-pointed at a new
     *  AID) — a ceremony created under the now-deleted binding can never be legitimately consumed. */
    public static final String IDENTITY_RESET = "IDENTITY_RESET";
    public static final String KERI_WALLET_TIMEOUT = "KERI_WALLET_TIMEOUT";
    public static final String KERI_STEP_TIMED_OUT = "KERI_STEP_TIMED_OUT";
    /** The credential failed validation for a reason none of the specific codes below covers: a malformed
     *  or tampered chain, a credential not issued to the presenting wallet, a broken edge. */
    public static final String CREDENTIAL_REJECTED = "CREDENTIAL_REJECTED";
    /** LOB-2531: the credential, or one it chains to, was revoked by its issuer. When the issuer's registry
     *  (or the presented chain) dates the revocation, the problem carries it as {@link #CREDENTIAL_INVALID_SINCE}.
     *  vLEI credentials don't expire, they are revoked, so this is also the "expired" case. */
    public static final String CREDENTIAL_REVOKED = "CREDENTIAL_REVOKED";
    /** LOB-2531: the credential's schema isn't one this deployment accepts, or isn't the schema it was
     *  presented as. */
    public static final String CREDENTIAL_SCHEMA_NOT_ACCEPTED = "CREDENTIAL_SCHEMA_NOT_ACCEPTED";
    /** LOB-2531: the issuer (standalone schema) or the chain's root (chained schema) isn't trusted. */
    public static final String CREDENTIAL_ISSUER_NOT_TRUSTED = "CREDENTIAL_ISSUER_NOT_TRUSTED";
    /** LOB-2531: the issuer's registry couldn't confirm the credential is still issued. Fails closed: an
     *  unanswered revocation question is not a "no". */
    public static final String CREDENTIAL_STATUS_UNKNOWN = "CREDENTIAL_STATUS_UNKNOWN";
    /** LOB-2531, raised by the signer checks (LOB-2502): the credential's LEI isn't the organisation's LEI. */
    public static final String CREDENTIAL_LEI_MISMATCH = "CREDENTIAL_LEI_MISMATCH";
    /** LOB-2531, raised by the signer checks (LOB-2502): the signer's role isn't accepted for this module. */
    public static final String SIGNER_ROLE_NOT_ALLOWED = "SIGNER_ROLE_NOT_ALLOWED";
    /** Problem property (UTC {@link LocalDateTime}): when the credential stopped being valid. */
    public static final String CREDENTIAL_INVALID_SINCE = "credentialInvalidSince";
    /** An IPEX exchange (apply/agree/admit) could not be built or sent to the linked AID — a
     *  transport/protocol failure talking to the KERI agent, distinct from {@link #KERI_WALLET_TIMEOUT}
     *  (no reply arrived in time) and {@link #CREDENTIAL_REJECTED} (a reply arrived but failed content
     *  validation). Added for {@code KeriCredentialService}. */
    public static final String CREDENTIAL_REQUEST_FAILED = "CREDENTIAL_REQUEST_FAILED";
    public static final String AUTH_BEGIN_ROLLED_BACK = "AUTH_BEGIN_ROLLED_BACK";
    public static final String AUTH_BEGIN_UNVERIFIED = "AUTH_BEGIN_UNVERIFIED";
    /** {@code KeriAuthBeginService#submitOwn} could not build/submit a fresh AUTH_BEGIN
     *  transaction because no {@code CardanoMetadataTxSubmitter} implementation is available in this
     *  deployment (the module is enabled without {@code blockchain_publisher}). Distinct from
     *  {@link #AUTH_BEGIN_UNVERIFIED}, which is the external-authority-verification path's equivalent
     *  failure for the same underlying cause. */
    public static final String AUTH_BEGIN_SUBMISSION_UNAVAILABLE = "AUTH_BEGIN_SUBMISSION_UNAVAILABLE";
    public static final String ATTESTATION_UNAVAILABLE = "ATTESTATION_UNAVAILABLE";
    public static final String OOBI_INVALID = "OOBI_INVALID";
    /** Fast-follow (whole-branch review, FF1): {@code KeriOobiService#resolveAndVerify} could not reach
     *  the KERI agent at all, or the agent itself reported a transient/server-side failure (connection
     *  refused, request timeout, an HTTP 5xx from KERIA) — distinct from {@link #OOBI_INVALID}, which
     *  means the agent was reachable and answered, but the OOBI/AID itself did not check out. Reported
     *  as a 503 so the caller knows to retry rather than fix the URL. */
    public static final String KERI_AGENT_UNAVAILABLE = "KERI_AGENT_UNAVAILABLE";
    public static final String TARGET_MISMATCH = "TARGET_MISMATCH";
    /** A wallet-confirmed remotesign anchor could not be verified against the ceremony's
     *  {@code metadataDigest} — no matching interaction event was found on the AID's KEL, or the
     *  event's seal list did not contain the expected digest. Also used for an
     *  unexpected error while performing that verification, since an unsupervised async worker must
     *  always resolve the ceremony rather than propagate (mirrors {@code KeriCredentialService}'s
     *  reuse of {@link #CREDENTIAL_REJECTED} for its validator's thrown-exception case). */
    public static final String ATTEST_SEAL_MISMATCH = "ATTEST_SEAL_MISMATCH";
    /** The ATTEST remotesign request itself could not be built or sent (no
     *  {@code AttestationTargetProvider} registered for the ceremony's target type, no local agent
     *  HabState, transport/protocol failure talking to the KERI agent) — distinct from
     *  {@link #KERI_WALLET_TIMEOUT} (no reply arrived in time) and {@link #ATTEST_SEAL_MISMATCH} (a
     *  reply arrived but did not verify). Mirrors {@link #CREDENTIAL_REQUEST_FAILED}'s role for IPEX. */
    public static final String ATTEST_REQUEST_FAILED = "ATTEST_REQUEST_FAILED";

    private KeriAttestationProblems() {
    }

    private static ProblemDetail of(HttpStatus status, String title, String detail) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setTitle(title);
        return problem;
    }

    public static ProblemDetail notFound(String title, String detail) {
        return of(HttpStatus.NOT_FOUND, title, detail);
    }

    public static ProblemDetail forbidden(String detail) {
        return of(HttpStatus.FORBIDDEN, CEREMONY_FORBIDDEN, detail);
    }

    public static ProblemDetail conflict(String title, String detail) {
        return of(HttpStatus.CONFLICT, title, detail);
    }

    public static ProblemDetail unprocessable(String title, String detail) {
        return of(HttpStatus.UNPROCESSABLE_ENTITY, title, detail);
    }

    public static ProblemDetail serviceUnavailable(String title, String detail) {
        return of(HttpStatus.SERVICE_UNAVAILABLE, title, detail);
    }

    /** A 422 credential failure, dated with when the credential stopped being valid when that is known. */
    public static ProblemDetail credentialProblem(String title, String detail, @Nullable LocalDateTime invalidSince) {
        ProblemDetail problem = unprocessable(title, detail);
        if (invalidSince != null) {
            problem.setProperty(CREDENTIAL_INVALID_SINCE, invalidSince);
        }
        return problem;
    }

    /** The {@link #CREDENTIAL_INVALID_SINCE} property of a problem, if it has one. */
    @Nullable
    public static LocalDateTime credentialInvalidSince(@Nullable ProblemDetail problem) {
        if (problem == null || problem.getProperties() == null) {
            return null;
        }
        return problem.getProperties().get(CREDENTIAL_INVALID_SINCE) instanceof LocalDateTime since ? since : null;
    }
}
