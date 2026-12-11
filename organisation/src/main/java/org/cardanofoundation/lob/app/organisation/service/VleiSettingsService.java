package org.cardanofoundation.lob.app.organisation.service;

import static org.springframework.http.HttpStatus.BAD_REQUEST;
import static org.springframework.http.HttpStatus.NOT_FOUND;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import io.vavr.control.Either;

import org.cardanofoundation.lob.app.organisation.domain.request.VleiSettingsUpdate;
import org.cardanofoundation.lob.app.organisation.domain.view.VleiSettingsView;
import org.cardanofoundation.lob.app.organisation.repository.OrganisationRepository;
import org.cardanofoundation.lob.app.organisation.service.validation.Lei;

/**
 * The organisation-level vLEI settings (LOB-2506): today only the LEI. The organisation entity is audited,
 * so every change is kept with who made it and when.
 */
@Service
@RequiredArgsConstructor
@Slf4j
@Transactional(readOnly = true)
public class VleiSettingsService {

    public static final String ORGANISATION_NOT_FOUND = "ORGANISATION_NOT_FOUND";
    public static final String INVALID_LEI = "INVALID_LEI";

    private final OrganisationRepository organisationRepository;

    public Either<ProblemDetail, VleiSettingsView> get(String organisationId) {
        return organisationRepository.findById(organisationId)
                .<Either<ProblemDetail, VleiSettingsView>>map(org -> Either.right(new VleiSettingsView(org.getLei())))
                .orElseGet(() -> Either.left(notFound(organisationId)));
    }

    @Transactional
    public Either<ProblemDetail, VleiSettingsView> update(String organisationId, VleiSettingsUpdate update) {
        String lei = Lei.normalise(update.getLei());
        if (lei != null && !Lei.isValid(lei)) {
            ProblemDetail problem = ProblemDetail.forStatusAndDetail(BAD_REQUEST,
                    "'%s' is not a valid LEI: it needs 20 letters or digits with valid check digits (ISO 17442).".formatted(lei));
            problem.setTitle(INVALID_LEI);

            return Either.left(problem);
        }

        return organisationRepository.findById(organisationId)
                .<Either<ProblemDetail, VleiSettingsView>>map(org -> {
                    org.setLei(lei);
                    organisationRepository.save(org);
                    log.info("LEI of organisation {} {}", organisationId, lei == null ? "cleared" : "set");

                    return Either.right(new VleiSettingsView(lei));
                })
                .orElseGet(() -> Either.left(notFound(organisationId)));
    }

    private static ProblemDetail notFound(String organisationId) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(NOT_FOUND,
                "Organisation %s not found.".formatted(organisationId));
        problem.setTitle(ORGANISATION_NOT_FOUND);

        return problem;
    }

}
