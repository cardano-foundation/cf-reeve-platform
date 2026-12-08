package org.cardanofoundation.lob.app.keri_attestation.publishing_set;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;

/** Problem titles of the publishing-set flow. The frontend switches on the title. */
public final class PublishingSetProblems {

    public static final String PUBLISHING_SET_NOT_FOUND = "PUBLISHING_SET_NOT_FOUND";
    public static final String PUBLISHING_SET_MODULE_UNKNOWN = "PUBLISHING_SET_MODULE_UNKNOWN";
    public static final String PUBLISHING_SET_INVALID_STATE = "PUBLISHING_SET_INVALID_STATE";
    public static final String PUBLISHING_SET_EXPIRED = "PUBLISHING_SET_EXPIRED";
    public static final String PUBLISHING_SET_FORBIDDEN = "PUBLISHING_SET_FORBIDDEN";
    public static final String PUBLISHING_SET_RECORDS_MISMATCH = "PUBLISHING_SET_RECORDS_MISMATCH";
    public static final String RECORDS_LOCKED = "RECORDS_LOCKED";
    public static final String NO_RECORDS = "NO_RECORDS";
    public static final String TOO_LARGE_TO_ATTEST = "TOO_LARGE_TO_ATTEST";
    public static final String ATTESTED_CONTENT_CHANGED = "ATTESTED_CONTENT_CHANGED";
    public static final String ATTESTED_ROOT_MISMATCH = "ATTESTED_ROOT_MISMATCH";
    public static final String PUBLISHING_SET_ALREADY_SIGNED = "PUBLISHING_SET_ALREADY_SIGNED";
    public static final String SIGNING_POLICY_INVALID = "SIGNING_POLICY_INVALID";

    private PublishingSetProblems() {
    }

    public static ProblemDetail of(HttpStatus status, String title, String detail) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setTitle(title);
        return problem;
    }

    public static ProblemDetail notFound(String detail) {
        return of(HttpStatus.NOT_FOUND, PUBLISHING_SET_NOT_FOUND, detail);
    }

    public static ProblemDetail conflict(String title, String detail) {
        return of(HttpStatus.CONFLICT, title, detail);
    }

    public static ProblemDetail unprocessable(String title, String detail) {
        return of(HttpStatus.UNPROCESSABLE_ENTITY, title, detail);
    }
}
