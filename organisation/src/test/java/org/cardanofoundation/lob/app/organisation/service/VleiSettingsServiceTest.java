package org.cardanofoundation.lob.app.organisation.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.cardanofoundation.lob.app.organisation.domain.entity.Organisation;
import org.cardanofoundation.lob.app.organisation.domain.request.VleiSettingsUpdate;
import org.cardanofoundation.lob.app.organisation.repository.OrganisationRepository;

class VleiSettingsServiceTest {

    private static final String ORG = "org-1";

    private OrganisationRepository repository;
    private VleiSettingsService service;
    private Organisation organisation;

    @BeforeEach
    void setUp() {
        repository = mock(OrganisationRepository.class);
        service = new VleiSettingsService(repository);
        organisation = Organisation.builder().id(ORG).name("Org").build();
        when(repository.findById(ORG)).thenReturn(Optional.of(organisation));
    }

    @Test
    void get_returnsNullLei_whenNotSet() {
        assertThat(service.get(ORG).get().getLei()).isNull();
    }

    @Test
    void update_normalisesAndStoresAValidLei() {
        var result = service.update(ORG, new VleiSettingsUpdate(" 506700ge1g29325qx363 "));

        assertThat(result.get().getLei()).isEqualTo("506700GE1G29325QX363");
        assertThat(organisation.getLei()).isEqualTo("506700GE1G29325QX363");
        verify(repository).save(organisation);
    }

    @Test
    void update_refusesAnInvalidLei_andStoresNothing() {
        var result = service.update(ORG, new VleiSettingsUpdate("506700GE1G29325QX364"));

        assertThat(result.getLeft().getTitle()).isEqualTo(VleiSettingsService.INVALID_LEI);
        assertThat(result.getLeft().getStatus()).isEqualTo(400);
        verify(repository, never()).save(any());
    }

    @Test
    void update_withBlankLei_clearsIt() {
        organisation.setLei("506700GE1G29325QX363");

        var result = service.update(ORG, new VleiSettingsUpdate(""));

        assertThat(result.get().getLei()).isNull();
        assertThat(organisation.getLei()).isNull();
    }

    @Test
    void unknownOrganisation_isNotFound() {
        when(repository.findById("nope")).thenReturn(Optional.empty());

        assertThat(service.get("nope").getLeft().getTitle()).isEqualTo(VleiSettingsService.ORGANISATION_NOT_FOUND);
        assertThat(service.update("nope", new VleiSettingsUpdate("506700GE1G29325QX363")).getLeft().getStatus())
                .isEqualTo(404);
    }

}
