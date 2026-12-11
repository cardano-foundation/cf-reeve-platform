package org.cardanofoundation.lob.app.funding.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

import java.io.ByteArrayOutputStream;
import java.io.StringReader;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.ComponentScan.Filter;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.FilterType;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.multipart.MultipartFile;

import com.opencsv.CSVReader;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import org.cardanofoundation.lob.app.funding.domain.entity.FundingEventEntity;
import org.cardanofoundation.lob.app.funding.domain.entity.MilestoneEntity;
import org.cardanofoundation.lob.app.funding.domain.entity.ProjectEntity;
import org.cardanofoundation.lob.app.funding.domain.enums.EventStatus;
import org.cardanofoundation.lob.app.funding.domain.enums.EventType;
import org.cardanofoundation.lob.app.funding.domain.request.BulkImportRequest;
import org.cardanofoundation.lob.app.funding.domain.request.MilestoneCreateRequest;
import org.cardanofoundation.lob.app.funding.domain.request.ProjectTreeNodeRequest;
import org.cardanofoundation.lob.app.funding.domain.request.ProjectWithMilestonesCreateRequest;
import org.cardanofoundation.lob.app.funding.domain.view.FundingBulkImportResult;
import org.cardanofoundation.lob.app.funding.domain.view.FundingRowError;
import org.cardanofoundation.lob.app.funding.domain.view.FundingRowWarning;
import org.cardanofoundation.lob.app.funding.domain.view.ProjectView;
import org.cardanofoundation.lob.app.funding.job.EventPublishJob;
import org.cardanofoundation.lob.app.funding.repository.FundingEventRepository;
import org.cardanofoundation.lob.app.funding.repository.FundingProjectRepository;
import org.cardanofoundation.lob.app.funding.repository.MilestoneRepository;
import org.cardanofoundation.lob.app.funding.service.FundingBulkImportService;
import org.cardanofoundation.lob.app.funding.service.FundingCsvExportService;
import org.cardanofoundation.lob.app.funding.service.ProjectTreeUpdateService;
import org.cardanofoundation.lob.app.funding.service.SpendingEventService;
import org.cardanofoundation.lob.app.funding.util.ErrorTitleConstants;
import org.cardanofoundation.lob.app.organisation.OrganisationPublicApiIF;
import org.cardanofoundation.lob.app.organisation.domain.entity.Currency;
import org.cardanofoundation.lob.app.organisation.domain.entity.Organisation;
import org.cardanofoundation.lob.app.support.security.KeycloakSecurityHelper;

/**
 * Real end-to-end regression tests for the bulk CSV importer, run against a real Postgres
 * (Testcontainers) through the actual, Spring-proxied {@link FundingBulkImportService} bean chain —
 * the one place in the suite that can observe real DB effects (persisted rows, absence of rows)
 * rather than mocked ones. {@code FundingBulkImportServiceTest} runs outside a Spring container,
 * where its transaction runner is an inert no-op, so it cannot prove DB-level behavior.
 *
 * <p>All CSV fixtures are embedded as string constants below rather than read from disk — earlier
 * versions of this test read them from the author's local {@code ~/Downloads}, which doesn't exist on
 * CI and made every one of these tests fail there.
 *
 * <p>Covers: every reference to an existing project, sub-project or milestone is by its permanent
 * <b>proId</b> (the ID columns), never by its editable title — a blank Sub Project ID / Milestone ID
 * means "create"; a root project's group is atomic — a failing sub-project or milestone row
 * anywhere in the group rolls back everything the group itself wrote (the root project, and any
 * sub-project or milestone from an earlier row in the same group), so a CSV group with one bad row
 * never leaves a partial project tree behind; a different, independent group (a different root
 * {@code Project Title}) earlier in the same file/request is unaffected; the Events file's
 * event-type-conditional column validation; and the duplicate-milestone-allocation crash fix.
 */
@SpringBootTest(classes = FundingBulkImportE2ETest.TestConfig.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Testcontainers
class FundingBulkImportE2ETest {

    private static final String ORG_ID = "org1";

    private static final String PROJECTS_MILESTONES_TEMPLATE_CSV = """
            Project Title,Project ID,Total Amount,Currency,Sub Project Title,Sub Project ID,Sub Total Amount,Milestone Title,Milestone ID,Milestone Amount,Milestone Date
            Project A,Project A,100000.00,USD,Sub One,sub-one,40000.00,Milestone One,ms-one,20000.00,2026-06-30
            Project A,,,,Sub One,sub-one,,Milestone Two,ms-two,20000.00,2026-07-15
            """;

    private static final String EVENTS_TEMPLATE_CSV = """
            Event Type,Funding ID,Funding Hash,Funding Entity,Currency RCY,Event Date,Category,Vendor,Amount FCY,Currency FCY,FX Rate,Amount RCY,Hash,Notes,Project Title,Project ID,Sub Project Title,Sub Project ID,Milestone Title,Milestone ID,Allocated Amount
            FUNDING,GRANT-2025-001,,Cardano Foundation,USD,2026-07-01,,,,,,40000.00,,,Project A,Project A,Sub One,sub-one,Milestone One,ms-one,20000.00
            FUNDING,GRANT-2025-001,,Cardano Foundation,USD,2026-07-01,,,,,,40000.00,,,Project A,Project A,Sub One,sub-one,Milestone Two,ms-two,20000.00
            SPENDING,GRANT-2025-001,,,USD,2026-07-20,Personnel,Vendor AB,36000.00,EUR,0.9,40000.00,,Invoice #INV-001,Project A,Project A,Sub One,sub-one,Milestone One,ms-one,20000.00
            SPENDING,GRANT-2025-001,,,USD,2026-07-20,Personnel,Vendor AB,36000.00,EUR,0.9,40000.00,,Invoice #INV-001,Project A,Project A,Sub One,sub-one,Milestone Two,ms-two,20000.00
            """;

    private static final String EVENTS_DUPLICATE_MILESTONE_ALLOCATION_CSV = """
            Event Type,Funding ID,Funding Hash,Funding Entity,Currency RCY,Event Date,Category,Vendor,Amount FCY,Currency FCY,FX Rate,Amount RCY,Hash,Notes,Project Title,Project ID,Sub Project Title,Sub Project ID,Milestone Title,Milestone ID,Allocated Amount
            FUNDING,GRANT-2025-Z,,Cardano Foundation,USD,2026-07-01,,,,,,2000.00,,,Dup Project,Dup Project,,,Dup Milestone,ms-dup-milestone,2000.00
            FUNDING,GRANT-2025-Z,,Cardano Foundation,USD,2026-07-01,,,,,,2000.00,,,Dup Project,Dup Project,,,Dup Milestone,ms-dup-milestone,2000.00
            """;

    // Root Project Title column entirely absent -> mandatory; the file fails to parse (a file-level
    // error via CsvParser.checkHeaders), nothing persisted.
    private static final String MISSING_PROJECT_TITLE_CSV = """
            Total Amount,Currency,Sub Project Title,Sub Total Amount
            100000.00,USD,Sub One,40000.00
            """;

    // Every column of the template is present in the header, but this row leaves Milestone Title/
    // Amount/Date blank (no milestone on this row) -> a sub-project always inherits the root's
    // currency (USD; there is no "Sub Currency" column in the template at all), and is created
    // successfully.
    private static final String MISSING_SUB_CURRENCY_CSV = """
            Project Title,Project ID,Total Amount,Currency,Sub Project Title,Sub Project ID,Sub Total Amount,Milestone Title,Milestone ID,Milestone Amount,Milestone Date
            Project D,Project D,100000.00,USD,Sub One,sub-one,40000.00,,,,
            """;

    // Sub Project Title blank, but Sub Total Amount filled -> this is an orphaned amount with no
    // title to attach it to (see ProjectMilestoneCsvLine#hasOrphanedSubProjectData), so the row
    // reports an error instead of silently discarding the amount; the root, being on an independent
    // row, still succeeds and no sub-project is created.
    private static final String BLANK_SUB_PROJECT_TITLE_CSV = """
            Project Title,Project ID,Total Amount,Currency,Sub Project Title,Sub Project ID,Sub Total Amount,Milestone Title,Milestone ID,Milestone Amount,Milestone Date
            Project E,Project E,100000.00,USD,,,40000.00,,,,
            """;

    // Sub Total Amount's header is present but its value is blank on this row -> required to create a
    // new sub-project; the sub-project row fails, the root is independent and still succeeds.
    private static final String MISSING_SUB_TOTAL_AMOUNT_CSV = """
            Project Title,Project ID,Total Amount,Currency,Sub Project Title,Sub Project ID,Sub Total Amount,Milestone Title,Milestone ID,Milestone Amount,Milestone Date
            Project C,Project C,100000.00,USD,Sub One,,,,,,
            """;

    // Root with one sub-project, which itself carries one milestone — seeds the tree used by the
    // currency-cascade regression test below. The root can't carry a milestone of its own here: a
    // project holds either milestones or sub-projects, never both.
    private static final String CASCADE_SEED_CSV = """
            Project Title,Project ID,Total Amount,Currency,Sub Project Title,Sub Project ID,Sub Total Amount,Milestone Title,Milestone ID,Milestone Amount,Milestone Date
            Project Cascade,Project Cascade,100000.00,USD,Sub One,sub-one,40000.00,Sub Milestone,sub-milestone,20000.00,2026-06-30
            """;

    // Only the root row's Currency cell changes; Sub Project/Milestone columns are left entirely
    // blank, so nothing here directly touches the sub-project or its milestone — any change to them
    // can only come from the root's currency change cascading down.
    private static final String CASCADE_CURRENCY_UPDATE_CSV = """
            Project Title,Project ID,Total Amount,Currency,Sub Project Title,Sub Project ID,Sub Total Amount,Milestone Title,Milestone ID,Milestone Amount,Milestone Date
            Project Cascade,Project Cascade,100000.00,EUR,,,,,,,
            """;

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16.3");

    @DynamicPropertySource
    static void registerProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        // funding's own migrations, plus support's (revinfo) and organisation's, all land under this
        // same classpath location since funding depends on both modules.
        registry.add("spring.flyway.locations", () -> "classpath:db/migration/postgresql/common", "classpath:db/migration/postgresql/api");
        // "validate" fails: several id columns are CHAR(64) in the migrations but mapped as plain
        // String @Id (no columnDefinition), which Hibernate's strict validator flags as a VARCHAR
        // mismatch even though it's a harmless, working mapping at the JDBC level. Flyway is the
        // schema source of truth here, so skip Hibernate's own DDL validation/generation entirely.
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "none");
        // The real CSV files used here are comma-separated; the app-wide default is ';'.
        registry.add("lob.csv.delimiter", () -> ",");
    }

    @Autowired
    private FundingBulkImportService bulkImportService;
    @Autowired
    private FundingProjectRepository projectRepository;
    @Autowired
    private MilestoneRepository milestoneRepository;
    @Autowired
    private FundingEventRepository fundingEventRepository;
    @Autowired
    private SpendingEventService spendingEventService;
    @Autowired
    private FundingCsvExportService fundingCsvExportService;
    @Autowired
    private ProjectTreeUpdateService projectTreeUpdateService;
    @MockitoBean
    private OrganisationPublicApiIF organisationPublicApi;
    @MockitoBean
    private KeycloakSecurityHelper keycloakSecurityHelper;

    @BeforeEach
    void allowOrganisationAccess() {
        when(keycloakSecurityHelper.canUserAccessOrg(anyString())).thenReturn(true);
        // Currency codes referenced by these CSVs (USD, EUR, ...) are registered/active in the org's
        // currency table by default; currencyCode() checks this rather than java.util.Currency.
        Currency activeCurrency = new Currency(new Currency.Id("org1", "x"), "ISO_4217:x", true);
        lenient().when(organisationPublicApi.findCurrencyByCustomerCurrencyCode(anyString(), anyString()))
                .thenReturn(Optional.of(activeCurrency));
    }

    @Test
    void eventsTemplateCsv_seededWithMatchingProjectsAndMilestones_importsCleanly() {
        when(organisationPublicApi.findByOrganisationId("org-events-good")).thenReturn(Optional.of(new Organisation()));
        seedProjectsAndMilestonesTemplate("org-events-good");

        MultipartFile file = new MockMultipartFile("file", "funding_events_template.csv", "text/csv", EVENTS_TEMPLATE_CSV.getBytes());

        BulkImportRequest request = BulkImportRequest.builder()
                .organisationId("org-events-good")
                .files(List.of(file))
                .build();

        FundingBulkImportResult result = bulkImportService.importFiles(request);

        assertThat(reasons(result)).isEmpty();
        assertThat(result.getEventsCreated()).isEqualTo(2);
    }

    @Test
    void reUploadingTheSameProjectsMilestonesAndEventsFiles_isASafeNoOp_notAValidationFailure() {
        // Regression test for a real bug: re-uploading the exact same Projects+Milestones and Events
        // files twice used to fail the second time — the milestone update spuriously tripped
        // "amount below total already allocated" (each milestone accumulates allocations from both
        // the FUNDING and SPENDING event, so resending its own unchanged amount could look smaller
        // than that combined total), and the Events file had no update path at all (it always tried
        // to create, colliding with the event's own deterministic id on the second upload).
        String orgId = "org-reupload-idempotent";
        when(organisationPublicApi.findByOrganisationId(orgId)).thenReturn(Optional.of(new Organisation()));

        MultipartFile projectsFile1 = new MockMultipartFile("file", "funding_projects_milestones_template.csv", "text/csv",
                PROJECTS_MILESTONES_TEMPLATE_CSV.getBytes());
        FundingBulkImportResult firstProjectsResult = bulkImportService.importFiles(BulkImportRequest.builder()
                .organisationId(orgId).files(List.of(projectsFile1)).build());
        assertThat(reasons(firstProjectsResult)).isEmpty();
        assertThat(firstProjectsResult.getProjectsCreated()).isEqualTo(2); // Project A + Sub One
        assertThat(firstProjectsResult.getMilestonesCreated()).isEqualTo(2); // Milestone One + Two

        MultipartFile eventsFile1 = new MockMultipartFile("file", "funding_events_template.csv", "text/csv",
                EVENTS_TEMPLATE_CSV.getBytes());
        FundingBulkImportResult firstEventsResult = bulkImportService.importFiles(BulkImportRequest.builder()
                .organisationId(orgId).files(List.of(eventsFile1)).build());
        assertThat(reasons(firstEventsResult)).isEmpty();
        assertThat(firstEventsResult.getEventsCreated()).isEqualTo(2); // one FUNDING, one SPENDING
        assertThat(firstEventsResult.getAllocationsCreated()).isEqualTo(4); // 2 milestone rows per event
        assertThat(firstEventsResult.getAllocationsUpdated()).isZero();

        // Second upload of the identical files — must be a clean no-op update, not a failure.
        MultipartFile projectsFile2 = new MockMultipartFile("file", "funding_projects_milestones_template.csv", "text/csv",
                PROJECTS_MILESTONES_TEMPLATE_CSV.getBytes());
        FundingBulkImportResult secondProjectsResult = bulkImportService.importFiles(BulkImportRequest.builder()
                .organisationId(orgId).files(List.of(projectsFile2)).build());
        assertThat(reasons(secondProjectsResult)).isEmpty();
        assertThat(secondProjectsResult.getProjectsCreated()).isZero();
        // Root (1) + Sub One resolved independently on each of its two rows (2) — sub-projects aren't
        // deduped across rows within a group, so the same sub-project can be legitimately counted more
        // than once when it's referenced by more than one row (here, once per milestone row).
        assertThat(secondProjectsResult.getProjectsUpdated()).isEqualTo(3);
        assertThat(secondProjectsResult.getMilestonesCreated()).isZero();
        assertThat(secondProjectsResult.getMilestonesUpdated()).isEqualTo(2);

        MultipartFile eventsFile2 = new MockMultipartFile("file", "funding_events_template.csv", "text/csv",
                EVENTS_TEMPLATE_CSV.getBytes());
        FundingBulkImportResult secondEventsResult = bulkImportService.importFiles(BulkImportRequest.builder()
                .organisationId(orgId).files(List.of(eventsFile2)).build());
        assertThat(reasons(secondEventsResult)).isEmpty();
        assertThat(secondEventsResult.getEventsCreated()).isZero();
        assertThat(secondEventsResult.getEventsUpdated()).isEqualTo(2);
        // Re-upload replaces each event's allocations wholesale — they are updates, not new allocations.
        assertThat(secondEventsResult.getAllocationsCreated()).isZero();
        assertThat(secondEventsResult.getAllocationsUpdated()).isEqualTo(4);
    }

    @Test
    void reUploadWithAGenuinelyChangedMilestoneAmount_isStillValidatedCorrectly() {
        // The idempotent-resend fix must not silently swallow *real* changes — an actual amount
        // change still has to pass FundingValidations for real (it just shouldn't be checked when
        // nothing changed).
        String orgId = "org-reupload-real-change";
        when(organisationPublicApi.findByOrganisationId(orgId)).thenReturn(Optional.of(new Organisation()));
        seedProjectAndMilestone(orgId, "Change Project", "Change Milestone"); // amount 10000.00

        // Fund + spend the milestone's full 10000.00 so it has a real allocation on record.
        String eventsCsv = """
                Event Type,Funding ID,Funding Hash,Funding Entity,Currency RCY,Event Date,Category,Vendor,Amount FCY,Currency FCY,FX Rate,Amount RCY,Hash,Notes,Project Title,Project ID,Sub Project Title,Sub Project ID,Milestone Title,Milestone ID,Allocated Amount
                FUNDING,GRANT-CHANGE,,Cardano Foundation,USD,2026-07-01,,,,,,10000.00,,,Change Project,Change Project,,,Change Milestone,ms-change-milestone,10000.00
                """;
        MultipartFile eventsFile = new MockMultipartFile("file", "fund.csv", "text/csv", eventsCsv.getBytes());
        FundingBulkImportResult fundResult = bulkImportService.importFiles(BulkImportRequest.builder()
                .organisationId(orgId).files(List.of(eventsFile)).build());
        assertThat(reasons(fundResult)).isEmpty();

        // LOB-2365: shrinking the milestone below its already-allocated 10000.00 no longer rejects
        // outright — this is a real change, not a same-value resend, but the edit proceeds exactly as
        // typed (the FUNDING event's own allocation is never rewritten) and the linked draft event is
        // instead marked ERROR for a human to review. Total Amount/Currency/Sub Project Title/Sub
        // Total Amount are present in the header but left blank: this row only touches the milestone,
        // not the root project.
        String shrinkCsv = """
                Project Title,Project ID,Total Amount,Currency,Sub Project Title,Sub Project ID,Sub Total Amount,Milestone Title,Milestone ID,Milestone Amount,Milestone Date
                Change Project,Change Project,,,,,,Change Milestone,ms-change-milestone,5000.00,2026-06-30
                """;
        MultipartFile shrinkFile = new MockMultipartFile("file", "shrink.csv", "text/csv", shrinkCsv.getBytes());
        FundingBulkImportResult shrinkResult = bulkImportService.importFiles(BulkImportRequest.builder()
                .organisationId(orgId).files(List.of(shrinkFile)).build());

        assertThat(reasons(shrinkResult)).isEmpty();
        assertThat(shrinkResult.getMilestonesUpdated()).isEqualTo(1);
        MilestoneEntity milestone = milestoneRepository.findByProjectIdAndMilestoneTitle(
                projectRepository.findByOrganisationIdAndProjectTitleAndParentProjectIsNull(orgId, "Change Project")
                        .orElseThrow().getId(),
                "Change Milestone").orElseThrow();
        assertThat(milestone.getMilestoneAmount()).isEqualByComparingTo("5000.00"); // the milestone's own figure IS updated...
        String fundingEventId = FundingEventEntity.id(orgId, EventType.FUNDING, "GRANT-CHANGE", null,
                "Cardano Foundation", "USD", null, null, null, null, null, new BigDecimal("10000.00"), LocalDate.of(2026, 7, 1));
        assertThat(fundingEventRepository.findById(fundingEventId).orElseThrow().getStatus())
                .as("the linked FUNDING event is flagged for human review, not silently left inconsistent")
                .isEqualTo(EventStatus.ERROR);
        // ...but the event's own already-recorded allocation is never rewritten — only its status changed.
        assertThat(fundingEventRepository.findById(fundingEventId).orElseThrow().getAmountRcy())
                .isEqualByComparingTo("10000.00");
    }

    @Test
    void rootCurrencyUpdate_cascadesToSubProjectAndItsMilestone() {
        // Regression test: updating a root project's currency via CSV used to leave descendant
        // sub-projects — and, transitively, their milestones — stuck on the old currency, even though
        // the root project's own record was correctly updated.
        String orgId = "org-currency-cascade";
        when(organisationPublicApi.findByOrganisationId(orgId)).thenReturn(Optional.of(new Organisation()));

        MultipartFile seedFile = new MockMultipartFile("file", "seed.csv", "text/csv", CASCADE_SEED_CSV.getBytes());
        FundingBulkImportResult seedResult = bulkImportService.importFiles(
                BulkImportRequest.builder().organisationId(orgId).files(List.of(seedFile)).build());
        assertThat(reasons(seedResult)).as("seed cascade tree").isEmpty();

        MultipartFile updateFile = new MockMultipartFile("file", "update.csv", "text/csv", CASCADE_CURRENCY_UPDATE_CSV.getBytes());
        FundingBulkImportResult updateResult = bulkImportService.importFiles(
                BulkImportRequest.builder().organisationId(orgId).files(List.of(updateFile)).build());

        assertThat(reasons(updateResult)).isEmpty();

        ProjectEntity root = projectRepository
                .findByOrganisationIdAndProjectTitleAndParentProjectIsNull(orgId, "Project Cascade").orElseThrow();
        ProjectEntity subProject = projectRepository.findByOrganisationIdAndProjectTitle(orgId, "Sub One")
                .stream().findFirst().orElseThrow();

        assertThat(root.getCurrency()).isEqualTo("EUR");
        assertThat(subProject.getCurrency()).as("sub-project currency must follow the root's").isEqualTo("EUR");
        assertThat(milestoneRepository.findByProjectIdAndMilestoneTitle(subProject.getId(), "Sub Milestone").orElseThrow().getCurrency())
                .as("sub-project's milestone currency must follow its (now-updated) project's")
                .isEqualTo("EUR");
    }

    @Test
    void fundingEventSingleRow_blankAmountFcyValue_importsCleanly() {
        when(organisationPublicApi.findByOrganisationId("org-events-single-funding")).thenReturn(Optional.of(new Organisation()));
        seedProjectAndMilestone("org-events-single-funding", "Seed Project X", "Seed Milestone X");

        // Every column of the template is present in the header, but a FUNDING row leaves "Amount FCY"
        // blank — the spend-only fields (category/vendor/amountFcy/currencyFcy/fxRate/hash/notes) are
        // only relevant to SPENDING events (FundingValidations.spendDetail), so this must import
        // cleanly. Amount RCY, however, is required for every event type and must equal the row's
        // allocated amount (2000.00).
        String csv = """
                Event Type,Funding ID,Funding Hash,Funding Entity,Currency RCY,Event Date,Category,Vendor,Amount FCY,Currency FCY,FX Rate,Amount RCY,Hash,Notes,Project Title,Project ID,Sub Project Title,Sub Project ID,Milestone Title,Milestone ID,Allocated Amount
                FUNDING,GRANT-SINGLE,,Cardano Foundation,USD,2026-07-01,,,,,,2000.00,,,Seed Project X,Seed Project X,,,Seed Milestone X,ms-seed-milestone-x,2000.00
                """;
        MultipartFile file = new MockMultipartFile("file", "single-funding-blank-amountfcy.csv", "text/csv", csv.getBytes());

        BulkImportRequest request = BulkImportRequest.builder()
                .organisationId("org-events-single-funding")
                .files(List.of(file))
                .build();

        FundingBulkImportResult result = bulkImportService.importFiles(request);

        assertThat(reasons(result)).isEmpty();
        assertThat(result.getEventsCreated()).isEqualTo(1);
    }

    // --- Funding ID uniqueness (FUNDING events only) ---

    @Test
    void twoFundingGroupsReusingTheSameFundingId_importAsSeparateEvents_whenHashDiffers() {
        // A Funding ID alone no longer determines a FUNDING event's identity — Funding Hash, Funding
        // Entity, Currency and Event Date are part of the key too (see FundingEventEntity#id). Two
        // FUNDING groups in the same file sharing a Funding ID but differing in Funding Hash are
        // distinct real-world grants (e.g. reusing an external reference under a different funder),
        // and must both import cleanly. A SPENDING event reusing that same Funding ID is, as always,
        // the normal, expected pattern (it spends against that grant).
        String orgId = "org-dup-funding-id";
        when(organisationPublicApi.findByOrganisationId(orgId)).thenReturn(Optional.of(new Organisation()));
        seedProjectAndMilestone(orgId, "Dup Project", "Dup Milestone");

        String csv = """
                Event Type,Funding ID,Funding Hash,Funding Entity,Currency RCY,Event Date,Category,Vendor,Amount FCY,Currency FCY,FX Rate,Amount RCY,Hash,Notes,Project Title,Project ID,Sub Project Title,Sub Project ID,Milestone Title,Milestone ID,Allocated Amount
                FUNDING,GRANT-DUP,hash-1,Cardano Foundation,USD,2026-07-01,,,,,,5000.00,,,Dup Project,Dup Project,,,Dup Milestone,ms-dup-milestone,5000.00
                FUNDING,GRANT-DUP,hash-2,Cardano Foundation,USD,2026-07-01,,,,,,3000.00,,,Dup Project,Dup Project,,,Dup Milestone,ms-dup-milestone,3000.00
                SPENDING,GRANT-DUP,hash-1,,USD,2026-07-20,Personnel,Vendor AB,4500.00,EUR,0.9,5000.00,,Invoice #1,Dup Project,Dup Project,,,Dup Milestone,ms-dup-milestone,5000.00
                """;
        MultipartFile file = new MockMultipartFile("file", "dup-funding-id.csv", "text/csv", csv.getBytes());

        FundingBulkImportResult result = bulkImportService.importFiles(
                BulkImportRequest.builder().organisationId(orgId).files(List.of(file)).build());

        assertThat(reasons(result)).isEmpty();
        // Two FUNDING groups (different Hash) plus one SPENDING group reusing GRANT-DUP: three events.
        assertThat(result.getEventsCreated()).isEqualTo(3);
    }

    @Test
    void distinctFundingEventKey_noLongerBlockedAtTheDbLevel_butAnExactDuplicateKeyStillIs() {
        // V1.7_100_4 dropped the Funding-ID-alone partial unique index: two FUNDING events sharing an
        // organisation + Funding ID but differing in Funding Hash (or Entity, Currency, Event Date)
        // are legitimately distinct events now, and save without conflict. An exact duplicate of the
        // full natural key still collides, though — it resolves to the identical primary key (see
        // FundingEventEntity#id), so the primary key itself is the final safety net for a race
        // between two concurrent app-level-validated requests, exactly as it already was for
        // SPENDING/REFUND events.
        String orgId = "org-dup-funding-id-db";
        FundingEventEntity first = FundingEventEntity.builder()
                .id(FundingEventEntity.id(orgId, EventType.FUNDING, "GRANT-DB-DUP", "hash-a", "Cardano Foundation", "USD", null, null, null, null, null, null, null))
                .eventType(EventType.FUNDING).status(EventStatus.DRAFT).organisationId(orgId)
                .fundingId("GRANT-DB-DUP").fundingHash("hash-a").fundingEntity("Cardano Foundation").currencyRcy("USD").build();
        fundingEventRepository.saveAndFlush(first);

        // Different Funding Hash, everything else the same: a distinct event now, no conflict.
        FundingEventEntity secondHash = FundingEventEntity.builder()
                .id(FundingEventEntity.id(orgId, EventType.FUNDING, "GRANT-DB-DUP", "hash-b", "Cardano Foundation", "USD", null, null, null, null, null, null, null))
                .eventType(EventType.FUNDING).status(EventStatus.DRAFT).organisationId(orgId)
                .fundingId("GRANT-DB-DUP").fundingHash("hash-b").fundingEntity("Cardano Foundation").currencyRcy("USD").build();
        assertThat(fundingEventRepository.saveAndFlush(secondHash)).isNotNull();

        // Exact same key as `first` (including Hash and Entity): collides on the primary key itself.
        FundingEventEntity exactDuplicate = FundingEventEntity.builder()
                .id(FundingEventEntity.id(orgId, EventType.FUNDING, "GRANT-DB-DUP", "hash-a", "Cardano Foundation", "USD", null, null, null, null, null, null, null))
                .eventType(EventType.FUNDING).status(EventStatus.DRAFT).organisationId(orgId)
                .fundingId("GRANT-DB-DUP").fundingHash("hash-a").fundingEntity("Cardano Foundation").currencyRcy("USD").build();
        assertThatThrownBy(() -> fundingEventRepository.saveAndFlush(exactDuplicate))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("pk_funding_event");
    }

    @Test
    void spendingEventSingleRow_missingCategoryVendorAmountColumns_reportsCleanValidationError() {
        when(organisationPublicApi.findByOrganisationId("org-events-single-spending")).thenReturn(Optional.of(new Organisation()));
        seedProjectAndMilestone("org-events-single-spending", "Seed Project Y", "Seed Milestone Y");

        // Every column of the template is present in the header, but a SPENDING event leaves
        // Category/Vendor/Amount FCY/Currency FCY/FX Rate/Amount RCY blank — these ARE required for
        // SPENDING per FundingValidations.spendDetail, and must fail with a clean 400-shaped row error,
        // not an exception.
        String csv = """
                Event Type,Funding ID,Funding Hash,Funding Entity,Currency RCY,Event Date,Category,Vendor,Amount FCY,Currency FCY,FX Rate,Amount RCY,Hash,Notes,Project Title,Project ID,Sub Project Title,Sub Project ID,Milestone Title,Milestone ID,Allocated Amount
                SPENDING,GRANT-SINGLE-2,,,USD,2026-07-20,,,,,,,,,Seed Project Y,Seed Project Y,,,Seed Milestone Y,ms-seed-milestone-y,2000.00
                """;
        MultipartFile file = new MockMultipartFile("file", "single-spending-blank-cols.csv", "text/csv", csv.getBytes());

        BulkImportRequest request = BulkImportRequest.builder()
                .organisationId("org-events-single-spending")
                .files(List.of(file))
                .build();

        FundingBulkImportResult result = bulkImportService.importFiles(request);

        // Currency RCY is present ("USD") — the message must name only the fields that are actually missing.
        assertThat(reasons(result)).containsExactly(
                "Missing required field(s) for a SPENDING event: amountFcy, amountRcy, currencyFcy, fxRate");
        assertThat(result.getEventsCreated()).isZero();
    }

    @Test
    void duplicateMilestoneAllocationRowsInSameEvent_reportsCleanValidationErrorInsteadOfCrashing() {
        when(organisationPublicApi.findByOrganisationId("org-events-dup-alloc")).thenReturn(Optional.of(new Organisation()));

        // Seed a project + milestone whose titles literally match the ones referenced in the CSV, so
        // the error we see is caused by the CSV's own content (two identical rows allocating to the
        // same milestone), not by an unrelated "not found".
        seedProjectAndMilestone("org-events-dup-alloc", "Dup Project", "Dup Milestone");

        MultipartFile file = new MockMultipartFile("file", "funding_events_duplicate_allocation.csv", "text/csv",
                EVENTS_DUPLICATE_MILESTONE_ALLOCATION_CSV.getBytes());

        BulkImportRequest request = BulkImportRequest.builder()
                .organisationId("org-events-dup-alloc")
                .files(List.of(file))
                .build();

        // Must not throw — SpendingEventService.populateNode now rejects the duplicate allocation with a
        // clean ProblemDetail before Hibernate ever sees two EventMilestoneAllocationEntity rows sharing
        // the same (eventId, milestoneId) id (which previously surfaced as an uncaught DuplicateKeyException).
        FundingBulkImportResult result = bulkImportService.importFiles(request);

        assertThat(reasons(result)).containsExactly(
                "Duplicate allocation to the same milestone in this event: Dup Milestone");
        assertThat(result.getEventsCreated()).isZero();
    }

    @Test
    void eventsCsv_unknownProjectId_reportsNotFound() {
        String orgId = "org-events-unknown-title";
        when(organisationPublicApi.findByOrganisationId(orgId)).thenReturn(Optional.of(new Organisation()));
        seedProjectAndMilestone(orgId, "Seed Project Z", "Seed Milestone Z");

        String csv = """
                Event Type,Funding ID,Funding Hash,Funding Entity,Currency RCY,Event Date,Category,Vendor,Amount FCY,Currency FCY,FX Rate,Amount RCY,Hash,Notes,Project Title,Project ID,Sub Project Title,Sub Project ID,Milestone Title,Milestone ID,Allocated Amount
                FUNDING,GRANT-TITLE,,Cardano Foundation,USD,2026-07-01,,,,,,2000.00,,,Never Seeded Project,never-seeded,,,Seed Milestone Z,ms-seed-milestone-z,2000.00
                """;
        MultipartFile file = new MockMultipartFile("file", "events-unknown-title.csv", "text/csv", csv.getBytes());

        BulkImportRequest request = BulkImportRequest.builder()
                .organisationId(orgId)
                .files(List.of(file))
                .build();

        FundingBulkImportResult result = bulkImportService.importFiles(request);

        assertThat(reasons(result)).containsExactly("Project ID 'never-seeded' not found");
        assertThat(result.getEventsCreated()).isZero();
    }

    @Test
    void eventsCsv_sameSubProjectIdUnderTwoRoots_ambiguousWithoutDisambiguation_resolvedWithRootAndSubProjectId() {
        // Two different roots each have a sub-project with the same Sub Project ID "twin-sub" (proIds are
        // only unique under their parent) — a bare Project ID reference to "twin-sub" alone cannot tell
        // which one is meant. Root X's Twin Sub and Root Y's
        // Twin Sub deliberately have differently-named milestones, so a correct resolution to Root Y's
        // Twin Sub is provable: if disambiguation picked the wrong one (Root X's), "Milestone One"
        // wouldn't exist under it and the import would fail with "milestone not found" instead of
        // succeeding.
        String orgId = "org-events-subproject-disambiguation";
        when(organisationPublicApi.findByOrganisationId(orgId)).thenReturn(Optional.of(new Organisation()));

        String seedRootX = """
                Project Title,Project ID,Total Amount,Currency,Sub Project Title,Sub Project ID,Sub Total Amount,Milestone Title,Milestone ID,Milestone Amount,Milestone Date
                Root X,Root X,50000.00,USD,Twin Sub,twin-sub,50000.00,Wrong Milestone,x-wrong-milestone,10000.00,2026-06-30
                """;
        String seedRootY = """
                Project Title,Project ID,Total Amount,Currency,Sub Project Title,Sub Project ID,Sub Total Amount,Milestone Title,Milestone ID,Milestone Amount,Milestone Date
                Root Y,Root Y,50000.00,USD,Twin Sub,twin-sub,50000.00,Milestone One,y-milestone-one,10000.00,2026-06-30
                """;
        FundingBulkImportResult seedXResult = bulkImportService.importFiles(BulkImportRequest.builder()
                .organisationId(orgId).files(List.of(new MockMultipartFile("file", "x.csv", "text/csv", seedRootX.getBytes()))).build());
        assertThat(reasons(seedXResult)).isEmpty();
        FundingBulkImportResult seedYResult = bulkImportService.importFiles(BulkImportRequest.builder()
                .organisationId(orgId).files(List.of(new MockMultipartFile("file", "y.csv", "text/csv", seedRootY.getBytes()))).build());
        assertThat(reasons(seedYResult)).isEmpty();

        // Project ID "twin-sub" alone: ambiguous, since it matches two sub-projects.
        String ambiguousCsv = """
                Event Type,Funding ID,Funding Hash,Funding Entity,Currency RCY,Event Date,Category,Vendor,Amount FCY,Currency FCY,FX Rate,Amount RCY,Hash,Notes,Project Title,Project ID,Sub Project Title,Sub Project ID,Milestone Title,Milestone ID,Allocated Amount
                FUNDING,GRANT-AMBIG,,Cardano Foundation,USD,2026-07-01,,,,,,10000.00,,,Twin Sub,twin-sub,,,Milestone One,y-milestone-one,10000.00
                """;
        MultipartFile ambiguousFile = new MockMultipartFile("file", "ambiguous.csv", "text/csv", ambiguousCsv.getBytes());
        FundingBulkImportResult ambiguousResult = bulkImportService.importFiles(BulkImportRequest.builder()
                .organisationId(orgId).files(List.of(ambiguousFile)).build());
        assertThat(reasons(ambiguousResult)).hasSize(1);
        assertThat(reasons(ambiguousResult).get(0)).contains("twin-sub").contains("more than one project");
        assertThat(ambiguousResult.getEventsCreated()).isZero();

        // With Root Y named via Project ID and Twin Sub via Sub Project ID: resolved
        // deterministically to Root Y's Twin Sub, where "Milestone One" actually exists.
        String disambiguatedCsv = """
                Event Type,Funding ID,Funding Hash,Funding Entity,Currency RCY,Event Date,Category,Vendor,Amount FCY,Currency FCY,FX Rate,Amount RCY,Hash,Notes,Project Title,Project ID,Sub Project Title,Sub Project ID,Milestone Title,Milestone ID,Allocated Amount
                FUNDING,GRANT-DISAMBIG,,Cardano Foundation,USD,2026-07-01,,,,,,10000.00,,,Root Y,Root Y,Twin Sub,twin-sub,Milestone One,y-milestone-one,10000.00
                """;
        MultipartFile disambiguatedFile = new MockMultipartFile("file", "disambiguated.csv", "text/csv", disambiguatedCsv.getBytes());
        FundingBulkImportResult disambiguatedResult = bulkImportService.importFiles(BulkImportRequest.builder()
                .organisationId(orgId).files(List.of(disambiguatedFile)).build());

        assertThat(reasons(disambiguatedResult)).isEmpty();
        assertThat(disambiguatedResult.getEventsCreated()).isEqualTo(1);
    }

    @Test
    void eventsCsv_oneEventAllocatingToTwoRootsOneOfThemViaSubProjects_resolvesEveryRowAgainstItsOwnProject() {
        // Reproduces a user-reported bug: one event's allocation rows span two different root
        // projects, one of them (with several sub-projects, each carrying its own milestones) directly,
        // and the other via sub-projects. A sub-project row's milestone lookup was seen to resolve
        // against the OTHER root project instead of the row's own resolved sub-project — every row must
        // be validated only against the project it actually names.
        String orgId = "org-events-two-roots-subprojects";
        when(organisationPublicApi.findByOrganisationId(orgId)).thenReturn(Optional.of(new Organisation()));

        String seedJuno = """
                Project Title,Project ID,Total Amount,Currency,Sub Project Title,Sub Project ID,Sub Total Amount,Milestone Title,Milestone ID,Milestone Amount,Milestone Date
                Project Juno,Project Juno,100000.00,EUR,,,,Milestone 4,ms-juno-4,10000.00,2026-06-30
                Project Juno,,,,,,,Milestone 1,ms-juno-1,10000.00,2026-06-30
                """;
        String seedEmber = """
                Project Title,Project ID,Total Amount,Currency,Sub Project Title,Sub Project ID,Sub Total Amount,Milestone Title,Milestone ID,Milestone Amount,Milestone Date
                Project Ember,Project Ember,100000.00,EUR,Sub 2,Sub 2,10000.00,Milestone 2,ms-sub2-2,3000.00,2026-06-30
                Project Ember,,,,Sub 2,Sub 2,,Milestone 1,ms-sub2-1,3000.00,2026-06-30
                Project Ember,,,,Sub 3,Sub 3,10000.00,Milestone 1,ms-sub3-1,3000.00,2026-06-30
                Project Ember,,,,Sub 5,Sub 5,10000.00,Milestone 2,ms-sub5-2,3000.00,2026-06-30
                Project Ember,,,,Sub 6,Sub 6,10000.00,Milestone 2,ms-sub6-2,3000.00,2026-06-30
                Project Ember,,,,Sub 6,Sub 6,,Milestone 1,ms-sub6-1,3000.00,2026-06-30
                """;
        FundingBulkImportResult seedJunoResult = bulkImportService.importFiles(BulkImportRequest.builder()
                .organisationId(orgId).files(List.of(new MockMultipartFile("file", "juno.csv", "text/csv", seedJuno.getBytes()))).build());
        assertThat(reasons(seedJunoResult)).isEmpty();
        FundingBulkImportResult seedEmberResult = bulkImportService.importFiles(BulkImportRequest.builder()
                .organisationId(orgId).files(List.of(new MockMultipartFile("file", "ember.csv", "text/csv", seedEmber.getBytes()))).build());
        assertThat(reasons(seedEmberResult)).isEmpty();

        // Row order mirrors the reported file: a Juno row, several Ember sub-project rows, another
        // Juno row, more Ember sub-project rows — all one event (same Funding ID/hash/entity/date).
        String eventsCsv = """
                Event Type,Funding ID,Funding Hash,Funding Entity,Currency RCY,Event Date,Category,Vendor,Amount FCY,Currency FCY,FX Rate,Amount RCY,Hash,Notes,Project Title,Project ID,Sub Project Title,Sub Project ID,Milestone Title,Milestone ID,Allocated Amount
                FUNDING,GRANT-TWO-ROOTS,,Cardano Foundation,EUR,2026-07-01,,,,,,36.00,,,Project Juno,Project Juno,,,Milestone 4,ms-juno-4,1.00
                FUNDING,GRANT-TWO-ROOTS,,Cardano Foundation,EUR,2026-07-01,,,,,,36.00,,,Project Ember,Project Ember,Sub 6,Sub 6,Milestone 2,ms-sub6-2,2.00
                FUNDING,GRANT-TWO-ROOTS,,Cardano Foundation,EUR,2026-07-01,,,,,,36.00,,,Project Ember,Project Ember,Sub 2,Sub 2,Milestone 2,ms-sub2-2,3.00
                FUNDING,GRANT-TWO-ROOTS,,Cardano Foundation,EUR,2026-07-01,,,,,,36.00,,,Project Ember,Project Ember,Sub 3,Sub 3,Milestone 1,ms-sub3-1,4.00
                FUNDING,GRANT-TWO-ROOTS,,Cardano Foundation,EUR,2026-07-01,,,,,,36.00,,,Project Ember,Project Ember,Sub 2,Sub 2,Milestone 1,ms-sub2-1,5.00
                FUNDING,GRANT-TWO-ROOTS,,Cardano Foundation,EUR,2026-07-01,,,,,,36.00,,,Project Juno,Project Juno,,,Milestone 1,ms-juno-1,6.00
                FUNDING,GRANT-TWO-ROOTS,,Cardano Foundation,EUR,2026-07-01,,,,,,36.00,,,Project Ember,Project Ember,Sub 5,Sub 5,Milestone 2,ms-sub5-2,7.00
                FUNDING,GRANT-TWO-ROOTS,,Cardano Foundation,EUR,2026-07-01,,,,,,36.00,,,Project Ember,Project Ember,Sub 6,Sub 6,Milestone 1,ms-sub6-1,8.00
                """;
        MultipartFile eventsFile = new MockMultipartFile("file", "events-two-roots.csv", "text/csv", eventsCsv.getBytes());
        FundingBulkImportResult result = bulkImportService.importFiles(BulkImportRequest.builder()
                .organisationId(orgId).files(List.of(eventsFile)).build());

        assertThat(reasons(result)).isEmpty();
        assertThat(result.getEventsCreated()).isEqualTo(1);
        assertThat(result.getAllocationsCreated()).isEqualTo(8);
    }

    @Test
    void editCsv_matchesByIdNotTitle_soATitleThatDriftedIsRenamedInsteadOfDuplicated() {
        // Reproduces the reported bug: an existing milestone stored as "Milestone1" was re-sent as
        // "Milestone 1". Matched by title, that missed the existing row and created a second 10000
        // milestone, tripping "Entered amounts cannot exceed the total project amount". Matched by ID,
        // the same row is simply renamed.
        String orgId = "org-csv-id-not-title";
        when(organisationPublicApi.findByOrganisationId(orgId)).thenReturn(Optional.of(new Organisation()));
        String seedCsv = """
                Project Title,Project ID,Total Amount,Currency,Sub Project Title,Sub Project ID,Sub Total Amount,Milestone Title,Milestone ID,Milestone Amount,Milestone Date
                Music Festival,MFP,25000,USD,Marketing,MFP-S3,10000,Milestone1,MFP-S3-M1,10000,2026-03-30
                """;
        assertThat(reasons(bulkImportService.importFiles(BulkImportRequest.builder().organisationId(orgId)
                .files(List.of(new MockMultipartFile("file", "seed.csv", "text/csv", seedCsv.getBytes()))).build())))
                .as("seed").isEmpty();

        // Without IDs: a blank Sub Project ID means "create", so the duplicate title is reported with
        // the fix, and nothing is touched.
        String noIdsCsv = """
                Project Title,Project ID,Total Amount,Currency,Sub Project Title,Sub Project ID,Sub Total Amount,Milestone Title,Milestone ID,Milestone Amount,Milestone Date
                Music Festival,MFP,25000,USD,Marketing,,10000,Milestone 1,,10000,2026-03-30
                """;
        List<String> noIdsErrors = reasons(bulkImportService.importFiles(BulkImportRequest.builder().organisationId(orgId)
                .files(List.of(new MockMultipartFile("file", "no-ids.csv", "text/csv", noIdsCsv.getBytes()))).build()));
        assertThat(noIdsErrors).hasSize(1);
        assertThat(noIdsErrors.get(0)).contains("Sub Project ID is blank").contains("set Sub Project ID to edit the existing one");

        // With IDs: the existing milestone is found by MFP-S3-M1 and renamed — no second milestone.
        String withIdsCsv = """
                Project Title,Project ID,Total Amount,Currency,Sub Project Title,Sub Project ID,Sub Total Amount,Milestone Title,Milestone ID,Milestone Amount,Milestone Date
                Music Festival,MFP,25000,USD,Marketing,MFP-S3,10000,Milestone 1,MFP-S3-M1,10000,2026-03-30
                """;
        FundingBulkImportResult result = bulkImportService.importFiles(BulkImportRequest.builder().organisationId(orgId)
                .files(List.of(new MockMultipartFile("file", "with-ids.csv", "text/csv", withIdsCsv.getBytes()))).build());
        assertThat(reasons(result)).isEmpty();
        assertThat(result.getMilestonesCreated()).isZero();
        assertThat(result.getMilestonesUpdated()).isEqualTo(1);
        ProjectEntity root = projectRepository.findByOrganisationIdAndProIdAndParentProjectIsNull(orgId, "MFP").orElseThrow();
        ProjectEntity marketing = projectRepository.findByParentProjectIdAndProId(root.getId(), "MFP-S3").orElseThrow();
        assertThat(milestoneRepository.findByProjectIdAndProId(marketing.getId(), "MFP-S3-M1").orElseThrow().getMilestoneTitle())
                .isEqualTo("Milestone 1");
        assertThat(milestoneRepository.findByProjectIdAndMilestoneTitle(marketing.getId(), "Milestone1")).isEmpty();
    }

    @Test
    void followOnRowsWithBlankSubProjectId_addMilestonesToTheSubProjectCreatedEarlierInTheFile() {
        // The shape generator_funding.py produces: only a sub-project's first row carries its ID and Sub
        // Total Amount, later rows just repeat its title. Those rows must continue that sub-project rather
        // than try to create a second one ("Sub Total Amount is required to create sub-project"). Sub 2
        // has no ID on any row, so it's auto-assigned and still resolved by its title within the file.
        String orgId = "org-csv-follow-on-sub-rows";
        when(organisationPublicApi.findByOrganisationId(orgId)).thenReturn(Optional.of(new Organisation()));
        String csv = """
                Project Title,Project ID,Total Amount,Currency,Sub Project Title,Sub Project ID,Sub Total Amount,Milestone Title,Milestone ID,Milestone Amount,Milestone Date
                Project Orion,PRJ-1,1000,ADA,,,,,,,
                Project Orion,,,,Sub 1,PRJ-1-1,600,Milestone 1,PRJ-1-1-1,200,2026-11-25
                Project Orion,,,,Sub 1,,,Milestone 2,PRJ-1-1-2,400,2027-01-10
                Project Orion,,,,Sub 2,,400,Milestone 1,,150,2026-12-31
                Project Orion,,,,Sub 2,,,Milestone 2,,250,2027-02-14
                """;
        FundingBulkImportResult result = bulkImportService.importFiles(BulkImportRequest.builder().organisationId(orgId)
                .files(List.of(new MockMultipartFile("file", "funding-project_milestone.csv", "text/csv", csv.getBytes()))).build());

        assertThat(reasons(result)).isEmpty();
        assertThat(result.getProjectsCreated()).isEqualTo(3); // root + Sub 1 + Sub 2
        assertThat(result.getMilestonesCreated()).isEqualTo(4);
        ProjectEntity root = projectRepository.findByOrganisationIdAndProIdAndParentProjectIsNull(orgId, "PRJ-1").orElseThrow();
        assertThat(projectRepository.findByParentProjectId(root.getId())).hasSize(2);
        ProjectEntity sub1 = projectRepository.findByParentProjectIdAndProId(root.getId(), "PRJ-1-1").orElseThrow();
        assertThat(sub1.getTotalAmount()).isEqualByComparingTo("600");
        assertThat(milestoneRepository.findByProjectId(sub1.getId())).hasSize(2);
        ProjectEntity sub2 = projectRepository.findByParentProjectIdAndProjectTitle(root.getId(), "Sub 2").orElseThrow();
        assertThat(sub2.getTotalAmount()).isEqualByComparingTo("400");
        assertThat(milestoneRepository.findByProjectId(sub2.getId())).hasSize(2);
    }

    /** Seeds Project A/Sub One + Milestone One/Two exactly as the downloadable template does. */
    private void seedProjectsAndMilestonesTemplate(String orgId) {
        MultipartFile file = new MockMultipartFile("file", "funding_projects_milestones_template.csv", "text/csv",
                PROJECTS_MILESTONES_TEMPLATE_CSV.getBytes());
        FundingBulkImportResult result = bulkImportService.importFiles(BulkImportRequest.builder()
                .organisationId(orgId).files(List.of(file)).build());
        assertThat(result.getFiles().get(0).getRowErrors()).as("seed projects+milestones").isEmpty();
    }

    /** Seeds a root project and one milestone directly on it, via the real Projects+Milestones CSV path. */
    private void seedProjectAndMilestone(String orgId, String projectTitle, String milestoneTitle) {
        // Milestone ID is optional on CSV creation (auto-assigns when blank, same as the API — see
        // LOB-2384's CSV-optional-ID follow-up) — supplied explicitly here purely so a deterministic
        // value can be asserted on in tests, not because it's required.
        String milestoneId = "ms-" + milestoneTitle.toLowerCase().replace(" ", "-");
        String csv = "Project Title,Project ID,Total Amount,Currency,Sub Project Title,Sub Project ID,Sub Total Amount,Milestone Title,Milestone ID,Milestone Amount,Milestone Date\n"
                + projectTitle + "," + projectTitle + ",50000.00,USD,,,," + milestoneTitle + "," + milestoneId + ",10000.00,2026-06-30\n";
        MultipartFile file = new MockMultipartFile("file", "seed.csv", "text/csv", csv.getBytes());
        FundingBulkImportResult result = bulkImportService.importFiles(BulkImportRequest.builder()
                .organisationId(orgId).files(List.of(file)).build());
        assertThat(result.getFiles().get(0).getRowErrors()).as("seed project+milestone").isEmpty();
    }

    private static List<String> reasons(FundingBulkImportResult result) {
        return result.getFiles().get(0).getRowErrors().stream().map(FundingRowError::getReason).toList();
    }

    @Test
    void subProjectRowFailure_rollsBackTheRootFromTheSameGroup() {
        // A root's own columns are never split across a different row than its sub-project's (this
        // format's row shape makes an "orphan root" impossible by construction) — but the group as a
        // whole is atomic: a failing sub-project row still rolls back the root that was
        // resolved/created earlier in the very same group, so nothing is left half-built. The CSV can
        // be fixed and safely re-uploaded in full.
        when(organisationPublicApi.findByOrganisationId(ORG_ID)).thenReturn(Optional.of(new Organisation()));

        MultipartFile file = new MockMultipartFile(
                "file", "missing-sub-total-amount.csv", "text/csv", MISSING_SUB_TOTAL_AMOUNT_CSV.getBytes());

        BulkImportRequest request = BulkImportRequest.builder()
                .organisationId(ORG_ID)
                .files(List.of(file))
                .build();

        FundingBulkImportResult result = bulkImportService.importFiles(request);

        // The sub-project row error is still reported...
        assertThat(result.getFiles()).hasSize(1);
        assertThat(result.getFiles().get(0).getRowErrors()).isNotEmpty();
        // ...and now the root's own write is rolled back along with it — this is the part the
        // Mockito-based unit test cannot observe, since it has no real transaction to roll back.
        assertThat(result.getProjectsCreated()).isZero();
        assertThat(projectRepository.findByOrganisationIdAndProjectTitleAndParentProjectIsNull(ORG_ID, "Project C"))
                .isEmpty();
        assertThat(projectRepository.findByOrganisationIdAndProjectTitle(ORG_ID, "Sub One")).isEmpty();
    }

    @Test
    void secondSubProjectExceedingParentBudget_rollsBackTheRootAndTheFirstSubProjectAndItsMilestone() {
        // Reproduces the reported bug exactly: a root project, then two sub-projects each with one
        // milestone, where only the second sub-project fails validation (its total, combined with the
        // first sub-project's, exceeds the parent's budget). Before this fix, the root, the first
        // sub-project, and its milestone were left permanently persisted even though the request as a
        // whole reported a failure — this proves the whole group is now discarded together.
        String orgId = "org-cascade-budget-rollback";
        when(organisationPublicApi.findByOrganisationId(orgId)).thenReturn(Optional.of(new Organisation()));

        String csv = """
                Project Title,Project ID,Total Amount,Currency,Sub Project Title,Sub Project ID,Sub Total Amount,Milestone Title,Milestone ID,Milestone Amount,Milestone Date
                Project Cascade,Project Cascade,200,CHF,,,,,,,
                Project Cascade,,,,Sub 1,sub-1,190,Milestone 1,sub1-milestone-1,190,2026-10-08
                Project Cascade,,,,Sub 2,sub-2,190,Milestone 1,sub2-milestone-1,190,2026-09-24
                """;
        MultipartFile file = new MockMultipartFile("file", "funding-project_milestone.csv", "text/csv", csv.getBytes());

        BulkImportRequest request = BulkImportRequest.builder()
                .organisationId(orgId)
                .files(List.of(file))
                .build();

        FundingBulkImportResult result = bulkImportService.importFiles(request);

        assertThat(result.getFiles()).hasSize(1);
        assertThat(result.getFiles().get(0).getRowErrors()).hasSize(1);
        String reason = result.getFiles().get(0).getRowErrors().get(0).getReason();
        // The message must make the rollback itself visible, not just the validation failure — otherwise
        // there's no hint that row 2's already-succeeded sub-project and milestone were undone too.
        // The budget-exceeded text itself is the LOB-2365-standardized generic string — it no longer
        // names which sub-project/milestone (see FundingValidations#ENTERED_AMOUNTS_EXCEED_PROJECT_TOTAL)
        // — this test's own single row-error (asserted above) already pins it to the one offending row.
        assertThat(reason)
                .contains("Entered amounts cannot exceed the total project amount")
                .contains("rolled back")
                .contains("Project Cascade");
        // Nothing from the group survives — not the root, not the first (successful-on-its-own)
        // sub-project, not its milestone.
        assertThat(result.getProjectsCreated()).isZero();
        assertThat(result.getMilestonesCreated()).isZero();
        assertThat(result.getFiles().get(0).getRowsSucceeded()).isZero();
        assertThat(projectRepository.findByOrganisationIdAndProjectTitleAndParentProjectIsNull(orgId, "Project Cascade"))
                .isEmpty();
        assertThat(projectRepository.findByOrganisationIdAndProjectTitle(orgId, "Sub 1")).isEmpty();
        assertThat(projectRepository.findByOrganisationIdAndProjectTitle(orgId, "Sub 2")).isEmpty();
    }

    @Test
    void midGroupSubProjectAmountChange_rollsBackTheEarlierCleanMilestoneItKnockedOver() {
        // Reproduces the JIRA-reported edge case exactly: a project with one sub-project and three
        // milestone rows, where:
        //  - row 1 (Milestone One) fails outright: its Sub One amount of 150000 exceeds the parent's
        //    total of 100000, so Sub One isn't created yet on this row
        //  - row 2 (Milestone Two) is entirely clean on its own: Sub One (50000, within budget) gets
        //    created here instead, and Milestone Two (20000) fits under it
        //  - row 3 (Milestone Three) is also individually valid data, but it re-supplies a *different*
        //    Sub One amount (30000) than row 2 did — a legitimate-looking update — which knocks Sub
        //    One's budget below what Milestone Two and Milestone Three together now need (45000 over
        //    a 30000 budget), so Milestone Three's own creation fails
        // Before the group-atomicity fix, this produced exactly the reported bug: Project Test, Sub One
        // (at the amount row 3 silently changed it to), and Milestone Two were left permanently
        // persisted, Milestone Three was missing, and there was no direct signal that Sub One's amount
        // had been mutated as a side effect — a state re-uploading the file couldn't cleanly fix. Now
        // the whole group — root, Sub One, and Milestone Two included — must roll back together.
        String orgId = "org-midgroup-subamount-change";
        when(organisationPublicApi.findByOrganisationId(orgId)).thenReturn(Optional.of(new Organisation()));

        String csv = """
                Project Title,Project ID,Total Amount,Currency,Sub Project Title,Sub Project ID,Sub Total Amount,Milestone Title,Milestone ID,Milestone Amount,Milestone Date
                Project Test,Project Test,100000.00,USD,,,,,,,
                Project Test,,,,Sub One,sub-one,150000.00,Milestone One,milestone-one,20000.00,2026-06-30
                Project Test,,,,Sub One,sub-one,50000.00,Milestone Two,milestone-two,20000.00,2026-07-15
                Project Test,,,,Sub One,sub-one,30000.00,Milestone Three,milestone-three,25000.00,2026-08-01
                """;
        MultipartFile file = new MockMultipartFile("file", "funding-project_test_3_milestones.csv", "text/csv", csv.getBytes());

        BulkImportRequest request = BulkImportRequest.builder()
                .organisationId(orgId)
                .files(List.of(file))
                .build();

        FundingBulkImportResult result = bulkImportService.importFiles(request);

        // Both underlying issues are reported, and every one of them is annotated with the rollback
        // note for this project's group. Both budget-exceeded messages are now the same LOB-2365-
        // standardized generic string (see FundingValidations.ENTERED_AMOUNTS_EXCEED_PROJECT_TOTAL) —
        // row 1's sub-project-level and row 3's milestone-level failures are no longer distinguishable
        // by message text alone, only by which row each FundingRowError is attached to.
        assertThat(result.getFiles()).hasSize(1);
        List<String> reasons = reasons(result);
        assertThat(reasons)
                .hasSize(2)
                .allSatisfy(reason -> assertThat(reason).contains("Entered amounts cannot exceed the total project amount"))
                .allSatisfy(reason -> assertThat(reason).contains("rolled back").contains("Project Test"));
        // Nothing from the group survives — not the root, not Sub One (regardless of which amount it
        // was ever set to), not Milestone Two, which was individually clean and would have persisted
        // under the old, row-independent behavior.
        assertThat(result.getProjectsCreated()).isZero();
        assertThat(result.getMilestonesCreated()).isZero();
        assertThat(result.getFiles().get(0).getRowsSucceeded()).isZero();
        assertThat(projectRepository.findByOrganisationIdAndProjectTitleAndParentProjectIsNull(orgId, "Project Test"))
                .isEmpty();
        assertThat(projectRepository.findByOrganisationIdAndProjectTitle(orgId, "Sub One")).isEmpty();
    }

    @Test
    void updateGroupShrinksRootAndBothSubProjectsTogether_succeedsWhenTheWholeTreeStaysConsistent() {
        // Reproduces the real production scenario this whole feature was built for: a root project's
        // total, and both its sub-projects' (and their milestones') totals, shrink together in the same
        // CSV upload. Before this fix, ProjectService#updateProject's per-row coverage check would have
        // rejected the root's row against whichever sub-project's row hadn't been processed yet in this
        // same group (still at its old, larger total) — this proves the whole group is now validated as
        // one consistent unit, once, after every row in it has been applied.
        String orgId = "org-csv-tree-shrink";
        when(organisationPublicApi.findByOrganisationId(orgId)).thenReturn(Optional.of(new Organisation()));

        String seedCsv = """
                Project Title,Project ID,Total Amount,Currency,Sub Project Title,Sub Project ID,Sub Total Amount,Milestone Title,Milestone ID,Milestone Amount,Milestone Date
                Project Orion,Project Orion,705702.86,ADA,,,,,,,
                Project Orion,,,,Sub 1,sub-1,286728.71,Milestone 1,sub1-milestone-1,286728.71,2026-10-08
                Project Orion,,,,Sub 2,sub-2,418974.15,Milestone 1,sub2-milestone-1,418974.15,2026-09-24
                """;
        MultipartFile seedFile = new MockMultipartFile("file", "seed.csv", "text/csv", seedCsv.getBytes());
        FundingBulkImportResult seedResult = bulkImportService.importFiles(
                BulkImportRequest.builder().organisationId(orgId).files(List.of(seedFile)).build());
        assertThat(seedResult.getFiles().get(0).getRowErrors()).isEmpty();

        String updateCsv = """
                Project Title,Project ID,Total Amount,Currency,Sub Project Title,Sub Project ID,Sub Total Amount,Milestone Title,Milestone ID,Milestone Amount,Milestone Date
                Project Orion,Project Orion,100000,ADA,,,,,,,
                Project Orion,,,,Sub 1,sub-1,40000,Milestone 1,sub1-milestone-1,35000,2026-10-08
                Project Orion,,,,Sub 2,sub-2,60000,Milestone 1,sub2-milestone-1,55000,2026-09-24
                """;
        MultipartFile updateFile = new MockMultipartFile("file", "update.csv", "text/csv", updateCsv.getBytes());
        FundingBulkImportResult result = bulkImportService.importFiles(
                BulkImportRequest.builder().organisationId(orgId).files(List.of(updateFile)).build());

        assertThat(result.getFiles().get(0).getRowErrors()).isEmpty();
        assertThat(result.getProjectsUpdated()).isEqualTo(3); // root + 2 sub-projects
        assertThat(result.getMilestonesUpdated()).isEqualTo(2);

        ProjectEntity root = projectRepository.findByOrganisationIdAndProjectTitleAndParentProjectIsNull(orgId, "Project Orion").orElseThrow();
        assertThat(root.getTotalAmount()).isEqualByComparingTo("100000");
        ProjectEntity sub1 = projectRepository.findByOrganisationIdAndProjectTitle(orgId, "Sub 1").get(0);
        ProjectEntity sub2 = projectRepository.findByOrganisationIdAndProjectTitle(orgId, "Sub 2").get(0);
        assertThat(sub1.getTotalAmount()).isEqualByComparingTo("40000");
        assertThat(sub2.getTotalAmount()).isEqualByComparingTo("60000");
    }

    @Test
    void updateGroupShrinksRootOnly_rollsBackWholeGroup_whenASubProjectStillDoesNotFitAfterward() {
        // Same starting tree as above, but only the root and Sub 1 are resized down in the update file —
        // Sub 2 is left completely untouched at its old, larger total, so the root's new total still
        // can't cover its children even after every row in this group has been applied. The whole group
        // must roll back, including Sub 1's own (individually valid) shrink.
        String orgId = "org-csv-tree-shrink-inconsistent";
        when(organisationPublicApi.findByOrganisationId(orgId)).thenReturn(Optional.of(new Organisation()));

        String seedCsv = """
                Project Title,Project ID,Total Amount,Currency,Sub Project Title,Sub Project ID,Sub Total Amount,Milestone Title,Milestone ID,Milestone Amount,Milestone Date
                Project Orion 2,Project Orion 2,705702.86,ADA,,,,,,,
                Project Orion 2,,,,Sub 1,sub-1,286728.71,Milestone 1,sub1-milestone-1,286728.71,2026-10-08
                Project Orion 2,,,,Sub 2,sub-2,418974.15,Milestone 1,sub2-milestone-1,418974.15,2026-09-24
                """;
        MultipartFile seedFile = new MockMultipartFile("file", "seed.csv", "text/csv", seedCsv.getBytes());
        FundingBulkImportResult seedResult = bulkImportService.importFiles(
                BulkImportRequest.builder().organisationId(orgId).files(List.of(seedFile)).build());
        assertThat(seedResult.getFiles().get(0).getRowErrors()).isEmpty();

        String updateCsv = """
                Project Title,Project ID,Total Amount,Currency,Sub Project Title,Sub Project ID,Sub Total Amount,Milestone Title,Milestone ID,Milestone Amount,Milestone Date
                Project Orion 2,Project Orion 2,100000,ADA,,,,,,,
                Project Orion 2,,,,Sub 1,sub-1,40000,Milestone 1,sub1-milestone-1,35000,2026-10-08
                """;
        MultipartFile updateFile = new MockMultipartFile("file", "update.csv", "text/csv", updateCsv.getBytes());
        FundingBulkImportResult result = bulkImportService.importFiles(
                BulkImportRequest.builder().organisationId(orgId).files(List.of(updateFile)).build());

        assertThat(result.getFiles().get(0).getRowErrors()).hasSize(1);
        assertThat(result.getProjectsUpdated()).isZero();
        ProjectEntity root = projectRepository.findByOrganisationIdAndProjectTitleAndParentProjectIsNull(orgId, "Project Orion 2").orElseThrow();
        assertThat(root.getTotalAmount()).isEqualByComparingTo("705702.86"); // rolled back
        ProjectEntity sub1 = projectRepository.findByOrganisationIdAndProjectTitle(orgId, "Sub 1").get(0);
        assertThat(sub1.getTotalAmount()).isEqualByComparingTo("286728.71"); // rolled back
    }

    @Test
    void fullCsvLifecycle_createFundAndSpend_shrinkTriggersError_fixEventsBringsBackToDraft() {
        // The full CSV counterpart to the JSON PUT /projects + PUT /events walkthrough: create a project
        // via CSV, fund and spend it via CSV (one event of each type, each allocating across BOTH
        // sub-projects' milestones — the exact shape that would wrongly hit the cross-project block
        // instead of ERROR if Scenario B flagging weren't batched across the whole CSV group), shrink
        // the project via CSV (both events now exceed their milestones' new, smaller amounts and flip to
        // ERROR), then fix each event via a follow-up Events CSV and confirm it resets to DRAFT.
        String orgId = "org-csv-full-lifecycle";
        when(organisationPublicApi.findByOrganisationId(orgId)).thenReturn(Optional.of(new Organisation()));

        // 1. Create "Project Orion" with two sub-projects, each with one milestone.
        String createCsv = """
                Project Title,Project ID,Total Amount,Currency,Sub Project Title,Sub Project ID,Sub Total Amount,Milestone Title,Milestone ID,Milestone Amount,Milestone Date
                Project Orion,Project Orion,1000000.00,ADA,,,,,,,
                Project Orion,,,,Sub 1,sub-1,400000.00,Milestone 1,sub1-m1,400000.00,2026-10-08
                Project Orion,,,,Sub 2,sub-2,600000.00,Milestone 1,sub2-m1,600000.00,2026-09-24
                """;
        FundingBulkImportResult createResult = bulkImportService.importFiles(BulkImportRequest.builder()
                .organisationId(orgId).files(List.of(new MockMultipartFile("file", "create.csv", "text/csv", createCsv.getBytes())))
                .build());
        assertThat(reasons(createResult)).isEmpty();

        // 2. Fund it fully — one FUNDING event allocating across both sub-projects' milestones.
        String fundCsv = """
                Event Type,Funding ID,Funding Hash,Funding Entity,Currency RCY,Event Date,Category,Vendor,Amount FCY,Currency FCY,FX Rate,Amount RCY,Hash,Notes,Project Title,Project ID,Sub Project Title,Sub Project ID,Milestone Title,Milestone ID,Allocated Amount
                FUNDING,GRANT-CSV-0001,,Cardano Foundation,ADA,2026-09-01,,,,,,1000000.00,,,Project Orion,Project Orion,Sub 1,sub-1,Milestone 1,sub1-m1,400000.00
                FUNDING,GRANT-CSV-0001,,Cardano Foundation,ADA,2026-09-01,,,,,,1000000.00,,,Project Orion,Project Orion,Sub 2,sub-2,Milestone 1,sub2-m1,600000.00
                """;
        FundingBulkImportResult fundResult = bulkImportService.importFiles(BulkImportRequest.builder()
                .organisationId(orgId).files(List.of(new MockMultipartFile("file", "fund.csv", "text/csv", fundCsv.getBytes())))
                .build());
        assertThat(reasons(fundResult)).isEmpty();

        // 3. Spend some of it — one SPENDING event, also allocating across both sub-projects' milestones.
        String spendCsv = """
                Event Type,Funding ID,Funding Hash,Funding Entity,Currency RCY,Event Date,Category,Vendor,Amount FCY,Currency FCY,FX Rate,Amount RCY,Hash,Notes,Project Title,Project ID,Sub Project Title,Sub Project ID,Milestone Title,Milestone ID,Allocated Amount
                SPENDING,GRANT-CSV-1000,,,ADA,2026-09-10,Personnel,Vendor AB,250000.00,USD,1.0,250000.00,sha256:demo-csv-0001,Invoice #CSV-0001,Project Orion,Project Orion,Sub 1,sub-1,Milestone 1,sub1-m1,100000.00
                SPENDING,GRANT-CSV-1000,,,ADA,2026-09-10,Personnel,Vendor AB,250000.00,USD,1.0,250000.00,sha256:demo-csv-0001,Invoice #CSV-0001,Project Orion,Project Orion,Sub 2,sub-2,Milestone 1,sub2-m1,150000.00
                """;
        FundingBulkImportResult spendResult = bulkImportService.importFiles(BulkImportRequest.builder()
                .organisationId(orgId).files(List.of(new MockMultipartFile("file", "spend.csv", "text/csv", spendCsv.getBytes())))
                .build());
        assertThat(reasons(spendResult)).isEmpty();

        String fundingEventId = FundingEventEntity.id(orgId, EventType.FUNDING, "GRANT-CSV-0001", null,
                "Cardano Foundation", "ADA", null, null, null, null, null, null, LocalDate.of(2026, 9, 1));
        String spendingEventId = FundingEventEntity.id(orgId, EventType.SPENDING, "GRANT-CSV-1000", null, null, "ADA",
                "Personnel", "Vendor AB", "sha256:demo-csv-0001", new BigDecimal("250000.00"), "USD",
                new BigDecimal("250000.00"), LocalDate.of(2026, 9, 10));
        assertThat(fundingEventRepository.findById(fundingEventId).orElseThrow().getStatus()).isEqualTo(EventStatus.DRAFT);
        assertThat(fundingEventRepository.findById(spendingEventId).orElseThrow().getStatus()).isEqualTo(EventStatus.DRAFT);

        // 4. Shrink the project — both sub-projects' milestones shrink together, in the same CSV group.
        // Their combined new capacity (90,000 + 160,000 = 250,000) exactly matches the SPENDING event's
        // total, so it stays fixable purely by redistributing (its amountRcy is part of its identity —
        // see FundingEventEntity#id — so it can't just be lowered like FUNDING's can). Both milestones'
        // new amounts are still well below what the FUNDING event already allocated (400,000/600,000),
        // so it needs a real reduction, which — unlike SPENDING — it's free to do.
        String shrinkCsv = """
                Project Title,Project ID,Total Amount,Currency,Sub Project Title,Sub Project ID,Sub Total Amount,Milestone Title,Milestone ID,Milestone Amount,Milestone Date
                Project Orion,Project Orion,300000.00,,,,,,,,
                Project Orion,,,,Sub 1,sub-1,120000.00,Milestone 1,sub1-m1,90000.00,
                Project Orion,,,,Sub 2,sub-2,180000.00,Milestone 1,sub2-m1,160000.00,
                """;
        // A dry run reports the same warnings without blocking anything — what a UI preview would show.
        FundingBulkImportResult shrinkPreview = bulkImportService.importFiles(BulkImportRequest.builder()
                .organisationId(orgId).files(List.of(new MockMultipartFile("file", "shrink.csv", "text/csv", shrinkCsv.getBytes())))
                .dryRun(true).build());
        assertThat(shrinkPreview.getFiles().get(0).getRowWarnings()).extracting(FundingRowWarning::getRowNumber).containsExactly(2, 3);
        assertThat(fundingEventRepository.findById(fundingEventId).orElseThrow().getStatus()).isEqualTo(EventStatus.DRAFT);

        FundingBulkImportResult shrinkResult = bulkImportService.importFiles(BulkImportRequest.builder()
                .organisationId(orgId).files(List.of(new MockMultipartFile("file", "shrink.csv", "text/csv", shrinkCsv.getBytes())))
                .build());
        assertThat(reasons(shrinkResult)).isEmpty();
        assertThat(shrinkResult.getMilestonesUpdated()).isEqualTo(2);
        // One warning per shrunk milestone's row, each counting both events allocated to it.
        assertThat(shrinkResult.getFiles().get(0).getRowWarnings()).extracting(FundingRowWarning::getRowNumber).containsExactly(2, 3);
        assertThat(shrinkResult.getFiles().get(0).getRowWarnings()).extracting(FundingRowWarning::getReason).containsOnly(
                "Reducing the amount of Milestone 1 marks 2 already-allocated draft event(s) as blocked. "
                        + "They will need to be corrected before they can be published.");

        // Both events must be flagged ERROR — proving they're batched across the whole shrink group
        // (both milestones are in scope together), not checked one at a time (which would wrongly
        // cross-project-block instead, since each event allocates to both milestones).
        assertThat(fundingEventRepository.findById(fundingEventId).orElseThrow().getStatus())
                .as("FUNDING event no longer fits the shrunk milestones").isEqualTo(EventStatus.ERROR);
        assertThat(fundingEventRepository.findById(spendingEventId).orElseThrow().getStatus())
                .as("SPENDING event no longer fits the shrunk milestones").isEqualTo(EventStatus.ERROR);
        // Neither event's own recorded figures were ever rewritten by the shrink.
        assertThat(fundingEventRepository.findById(fundingEventId).orElseThrow().getAmountRcy()).isEqualByComparingTo("1000000.00");
        assertThat(fundingEventRepository.findById(spendingEventId).orElseThrow().getAmountRcy()).isEqualByComparingTo("250000.00");

        // 5. Fix the FUNDING event — same identity fields (fundingId/hash/entity/currencyRcy/eventDate,
        // none of which include amountRcy for FUNDING), smaller allocations that fit the shrunk budgets.
        String fixFundingCsv = """
                Event Type,Funding ID,Funding Hash,Funding Entity,Currency RCY,Event Date,Category,Vendor,Amount FCY,Currency FCY,FX Rate,Amount RCY,Hash,Notes,Project Title,Project ID,Sub Project Title,Sub Project ID,Milestone Title,Milestone ID,Allocated Amount
                FUNDING,GRANT-CSV-0001,,Cardano Foundation,ADA,2026-09-01,,,,,,50000.00,,,Project Orion,Project Orion,Sub 1,sub-1,Milestone 1,sub1-m1,20000.00
                FUNDING,GRANT-CSV-0001,,Cardano Foundation,ADA,2026-09-01,,,,,,50000.00,,,Project Orion,Project Orion,Sub 2,sub-2,Milestone 1,sub2-m1,30000.00
                """;
        FundingBulkImportResult fixFundingResult = bulkImportService.importFiles(BulkImportRequest.builder()
                .organisationId(orgId).files(List.of(new MockMultipartFile("file", "fix-funding.csv", "text/csv", fixFundingCsv.getBytes())))
                .build());
        assertThat(reasons(fixFundingResult)).isEmpty();
        assertThat(fundingEventRepository.findById(fundingEventId).orElseThrow().getStatus())
                .as("fixed FUNDING event resets from ERROR back to DRAFT").isEqualTo(EventStatus.DRAFT);
        assertThat(fundingEventRepository.findById(fundingEventId).orElseThrow().getAmountRcy()).isEqualByComparingTo("50000.00");

        // 6. Fix the SPENDING event — amountRcy is part of its identity, so it must stay exactly
        // 250,000.00 (same as before) for this to resolve to the same event; only the split across the
        // two milestones changes, to exactly their new capacities (90,000 + 160,000 = 250,000).
        String fixSpendingCsv = """
                Event Type,Funding ID,Funding Hash,Funding Entity,Currency RCY,Event Date,Category,Vendor,Amount FCY,Currency FCY,FX Rate,Amount RCY,Hash,Notes,Project Title,Project ID,Sub Project Title,Sub Project ID,Milestone Title,Milestone ID,Allocated Amount
                SPENDING,GRANT-CSV-1000,,,ADA,2026-09-10,Personnel,Vendor AB,250000.00,USD,1.0,250000.00,sha256:demo-csv-0001,Invoice #CSV-0001,Project Orion,Project Orion,Sub 1,sub-1,Milestone 1,sub1-m1,90000.00
                SPENDING,GRANT-CSV-1000,,,ADA,2026-09-10,Personnel,Vendor AB,250000.00,USD,1.0,250000.00,sha256:demo-csv-0001,Invoice #CSV-0001,Project Orion,Project Orion,Sub 2,sub-2,Milestone 1,sub2-m1,160000.00
                """;
        FundingBulkImportResult fixSpendingResult = bulkImportService.importFiles(BulkImportRequest.builder()
                .organisationId(orgId).files(List.of(new MockMultipartFile("file", "fix-spending.csv", "text/csv", fixSpendingCsv.getBytes())))
                .build());
        assertThat(reasons(fixSpendingResult)).isEmpty();
        assertThat(fundingEventRepository.findById(spendingEventId).orElseThrow().getStatus())
                .as("fixed SPENDING event resets from ERROR back to DRAFT").isEqualTo(EventStatus.DRAFT);
        assertThat(fundingEventRepository.findById(spendingEventId).orElseThrow().getAmountRcy()).isEqualByComparingTo("250000.00");
    }

    /**
     * Sweeps the "missing-*"/edge-case fixtures for the merged Projects+Milestones row shape. Every
     * fixture's header carries the full template — only the {@code value} in a given cell is missing
     * (blank), never the column itself (a column absent from the header row is now a file-level error,
     * see {@link FundingCsvTypeDetector#missingHeaders}). There is no "Sub Currency" column in the
     * template at all — a sub-project always defaults to the root's own currency; Project Title is
     * mandatory (its absence fails to parse at all); Sub Total Amount is required to <em>create</em> a
     * new sub-project, and a blank Sub Project Title with a Sub Total Amount present is an orphaned
     * amount with nothing to attach it to — both are row errors that now roll back the root too, since
     * a group is all-or-nothing.
     * Each case uses its own organisationId so the runs can't collide with each other in the shared
     * database.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("edgeCaseCsvCases")
    void edgeCaseCsvFiles_behaveAsCurrentlyValidated(String caseName, String csvContent, String orgId,
            String rootProjectTitle, boolean expectRootSuccess, boolean expectSubProjectCreated, boolean expectAnyError) {
        when(organisationPublicApi.findByOrganisationId(orgId)).thenReturn(Optional.of(new Organisation()));

        MultipartFile file = new MockMultipartFile("file", caseName + ".csv", "text/csv", csvContent.getBytes());

        BulkImportRequest request = BulkImportRequest.builder()
                .organisationId(orgId)
                .files(List.of(file))
                .build();

        FundingBulkImportResult result = bulkImportService.importFiles(request);
        boolean rootPersisted = projectRepository
                .findByOrganisationIdAndProjectTitleAndParentProjectIsNull(orgId, rootProjectTitle).isPresent();
        boolean subProjectPersisted = !projectRepository.findByOrganisationIdAndProjectTitle(orgId, "Sub One").isEmpty();

        if (expectRootSuccess) {
            assertThat(rootPersisted).as("%s: root %s should be persisted", caseName, rootProjectTitle).isTrue();
            assertThat(result.getProjectsCreated()).isGreaterThanOrEqualTo(1);
        } else {
            assertThat(rootPersisted).as("%s: root %s should NOT be persisted", caseName, rootProjectTitle).isFalse();
            assertThat(result.getProjectsCreated()).isZero();
        }
        assertThat(subProjectPersisted).as("%s: Sub One created?", caseName).isEqualTo(expectSubProjectCreated);
        if (expectAnyError) {
            assertThat(result.getFiles().get(0).getRowErrors()).as("%s: expected a row/file error", caseName).isNotEmpty();
        } else {
            assertThat(result.getFiles().get(0).getRowErrors()).as("%s: expected no error", caseName).isEmpty();
        }
    }

    static Stream<Arguments> edgeCaseCsvCases() {
        return Stream.of(
                arguments("missing-project-title", MISSING_PROJECT_TITLE_CSV, "org-missing-project-title", "Project A", false, false, true),
                arguments("missing-sub-currency", MISSING_SUB_CURRENCY_CSV, "org-missing-sub-currency", "Project D", true, true, false),
                // A blank Sub Project Title with a Sub Total Amount present is an orphaned amount —
                // reported as a row error, not silently dropped — which now rolls back the root too
                // (a group is all-or-nothing).
                arguments("blank-sub-project-title", BLANK_SUB_PROJECT_TITLE_CSV, "org-blank-sub-project-title", "Project E", false, false, true),
                arguments("missing-sub-total-amount", MISSING_SUB_TOTAL_AMOUNT_CSV, "org-missing-sub-total-amount", "Project C", false, false, true)
        );
    }

    // -------------------------------------------------------------------------
    // LOB-2333 / LOB-2334 — Events CSV error-message regression coverage. Each row below forces
    // exactly one of the five failure modes named in the ticket, isolated under its own Funding ID
    // so the groups don't interfere with each other, and asserts both the error title and that the
    // message text actually names the real cause (not a generic/misleading one).
    // -------------------------------------------------------------------------

    private static final String TICKET_STRUCTURE_CSV = """
            Project Title,Project ID,Total Amount,Currency,Sub Project Title,Sub Project ID,Sub Total Amount,Milestone Title,Milestone ID,Milestone Amount,Milestone Date
            Ticket Project,Ticket Project,100000.00,EUR,Ticket Sub,ticket-sub,50000.00,Ticket Milestone,ticket-milestone,20000.00,2026-06-30
            """;

    private static final String TICKET_PUBLISHED_SEED_CSV = """
            Event Type,Funding ID,Funding Hash,Funding Entity,Currency RCY,Event Date,Category,Vendor,Amount FCY,Currency FCY,FX Rate,Amount RCY,Hash,Notes,Project Title,Project ID,Sub Project Title,Sub Project ID,Milestone Title,Milestone ID,Allocated Amount
            FUNDING,TICKET-PUBLISHED,,Cardano Foundation,EUR,2026-06-01,,,,,,5000.00,,,Ticket Project,Ticket Project,Ticket Sub,ticket-sub,Ticket Milestone,ticket-milestone,5000.00
            """;

    private static final String TICKET_FIVE_ERRORS_CSV = """
            Event Type,Funding ID,Funding Hash,Funding Entity,Currency RCY,Event Date,Category,Vendor,Amount FCY,Currency FCY,FX Rate,Amount RCY,Hash,Notes,Project Title,Project ID,Sub Project Title,Sub Project ID,Milestone Title,Milestone ID,Allocated Amount
            FUNDING,TICKET-ERR-1,,Cardano Foundation,EUR,2026-06-01,,,,,,,,,Ticket Project,Ticket Project,Ticket Sub,ticket-sub,Ticket Milestone,ticket-milestone,1000.00
            FUNDING,TICKET-ERR-2,,Cardano Foundation,USD,2026-06-01,,,,,,1000.00,,,Ticket Project,Ticket Project,Ticket Sub,ticket-sub,Ticket Milestone,ticket-milestone,1000.00
            FUNDING,TICKET-ERR-3,,Cardano Foundation,EUR,2026-06-01,,,,,,1000.00,,,Ticket Project,Ticket Project,,,Ticket Milestone,ticket-milestone,1000.00
            FUNDING,TICKET-ERR-4,,Cardano Foundation,EUR,2026-06-01,,,,,,1000.00,,,Nonexistent Project,nonexistent-project,,,Ticket Milestone,ticket-milestone,1000.00
            FUNDING,TICKET-PUBLISHED,,Cardano Foundation,EUR,2026-06-01,,,,,,5000.00,,,Ticket Project,Ticket Project,Ticket Sub,ticket-sub,Ticket Milestone,ticket-milestone,5000.00
            """;

    private static final String PARTLY_PUBLISHED_STRUCTURE_CSV = """
            Project Title,Project ID,Total Amount,Currency,Sub Project Title,Sub Project ID,Sub Total Amount,Milestone Title,Milestone ID,Milestone Amount,Milestone Date
            Partly Project,partly,100000.00,USD,Sub One,sub-one,40000.00,Milestone One,ms-one,40000.00,2026-06-30
            Partly Project,,,,Sub Two,sub-two,30000.00,Milestone Two,ms-two,30000.00,2026-06-30
            """;

    private static final String PARTLY_PUBLISHED_EVENT_CSV = """
            Event Type,Funding ID,Funding Hash,Funding Entity,Currency RCY,Event Date,Category,Vendor,Amount FCY,Currency FCY,FX Rate,Amount RCY,Hash,Notes,Project Title,Project ID,Sub Project Title,Sub Project ID,Milestone Title,Milestone ID,Allocated Amount
            FUNDING,PARTLY-PUBLISHED,,Cardano Foundation,USD,2026-06-01,,,,,,10000.00,,,Partly Project,partly,Sub One,sub-one,Milestone One,ms-one,10000.00
            """;

    // Root and Sub One resent unchanged; only Sub Two's title and amount (and its milestone) change.
    private static final String PARTLY_PUBLISHED_EDIT_SUB_TWO_CSV = """
            Project Title,Project ID,Total Amount,Currency,Sub Project Title,Sub Project ID,Sub Total Amount,Milestone Title,Milestone ID,Milestone Amount,Milestone Date
            Partly Project,partly,100000.00,USD,Sub One,sub-one,40000.00,Milestone One,ms-one,40000.00,2026-06-30
            Partly Project,,,,Sub Two Renamed,sub-two,50000.00,Milestone Two,ms-two,45000.00,2026-06-30
            """;

    private static final String PARTLY_PUBLISHED_EDIT_SUB_ONE_CSV = """
            Project Title,Project ID,Total Amount,Currency,Sub Project Title,Sub Project ID,Sub Total Amount,Milestone Title,Milestone ID,Milestone Amount,Milestone Date
            Partly Project,partly,100000.00,USD,Sub One Renamed,sub-one,40000.00,,,,
            """;

    /** Seeds root + Sub One + Sub Two (one milestone each) and publishes an event allocated to Sub One's milestone. */
    private ProjectEntity seedPartlyPublishedProject(String orgId) {
        when(organisationPublicApi.findByOrganisationId(orgId)).thenReturn(Optional.of(new Organisation()));
        assertThat(reasons(bulkImportService.importFiles(BulkImportRequest.builder().organisationId(orgId)
                .files(List.of(new MockMultipartFile("file", "structure.csv", "text/csv", PARTLY_PUBLISHED_STRUCTURE_CSV.getBytes())))
                .build()))).as("seed structure").isEmpty();
        assertThat(reasons(bulkImportService.importFiles(BulkImportRequest.builder().organisationId(orgId)
                .files(List.of(new MockMultipartFile("file", "event.csv", "text/csv", PARTLY_PUBLISHED_EVENT_CSV.getBytes())))
                .build()))).as("seed event").isEmpty();
        String eventId = FundingEventEntity.id(orgId, EventType.FUNDING, "PARTLY-PUBLISHED", null,
                "Cardano Foundation", "USD", null, null, null, null, null, null, LocalDate.of(2026, 6, 1));
        assertThat(spendingEventService.publish(eventId).isRight()).as("publish event").isTrue();
        return projectRepository.findByOrganisationIdAndProIdAndParentProjectIsNull(orgId, "partly").orElseThrow();
    }

    @Test
    void csv_editsUnpublishedSubProject_whenASiblingSubProjectIsPublished() {
        String orgId = "org-partly-csv";
        ProjectEntity root = seedPartlyPublishedProject(orgId);

        FundingBulkImportResult result = bulkImportService.importFiles(BulkImportRequest.builder().organisationId(orgId)
                .files(List.of(new MockMultipartFile("file", "edit.csv", "text/csv", PARTLY_PUBLISHED_EDIT_SUB_TWO_CSV.getBytes())))
                .build());

        assertThat(reasons(result)).isEmpty();
        ProjectEntity subTwo = projectRepository.findByParentProjectIdAndProId(root.getId(), "sub-two").orElseThrow();
        assertThat(subTwo.getProjectTitle()).isEqualTo("Sub Two Renamed");
        assertThat(subTwo.getTotalAmount()).isEqualByComparingTo("50000");
        assertThat(milestoneRepository.findByProjectIdAndProId(subTwo.getId(), "ms-two").orElseThrow().getMilestoneAmount())
                .isEqualByComparingTo("45000");
    }

    @Test
    void csv_rejectsEditingThePublishedSubProject() {
        String orgId = "org-partly-csv-locked";
        ProjectEntity root = seedPartlyPublishedProject(orgId);

        FundingBulkImportResult result = bulkImportService.importFiles(BulkImportRequest.builder().organisationId(orgId)
                .files(List.of(new MockMultipartFile("file", "edit.csv", "text/csv", PARTLY_PUBLISHED_EDIT_SUB_ONE_CSV.getBytes())))
                .build());

        assertThat(result.getFiles().get(0).getRowErrors()).extracting(FundingRowError::getTitle)
                .containsExactly(ErrorTitleConstants.SPENDING_EVENT_ALREADY_PUBLISHED);
        assertThat(projectRepository.findByParentProjectIdAndProId(root.getId(), "sub-one").orElseThrow().getProjectTitle())
                .isEqualTo("Sub One");
    }

    /** The full tree as the edit form resends it, with Sub One/Two's title and amounts overridable. */
    private static ProjectWithMilestonesCreateRequest partlyPublishedTree(String orgId, String subOneTitle,
            String subTwoTitle, String subTwoAmount, String milestoneTwoAmount) {
        ProjectWithMilestonesCreateRequest request = ProjectWithMilestonesCreateRequest.builder()
                .organisationId(orgId).projectTitle("Partly Project").proId("partly")
                .totalAmount(new BigDecimal("100000.00")).currency("USD").build();
        request.setMilestones(List.of());
        request.setSubProjects(List.of(
                ProjectTreeNodeRequest.builder().proId("sub-one").projectTitle(subOneTitle).totalAmount(new BigDecimal("40000.00"))
                        .milestones(List.of(MilestoneCreateRequest.builder().proId("ms-one").milestoneTitle("Milestone One")
                                .milestoneAmount(new BigDecimal("40000.00")).currency("USD").milestoneDate(LocalDate.of(2026, 6, 30)).build()))
                        .build(),
                ProjectTreeNodeRequest.builder().proId("sub-two").projectTitle(subTwoTitle).totalAmount(new BigDecimal(subTwoAmount))
                        .milestones(List.of(MilestoneCreateRequest.builder().proId("ms-two").milestoneTitle("Milestone Two")
                                .milestoneAmount(new BigDecimal(milestoneTwoAmount)).currency("USD").milestoneDate(LocalDate.of(2026, 6, 30)).build()))
                        .build()));
        return request;
    }

    @Test
    void api_editsUnpublishedSubProject_whenASiblingSubProjectIsPublished() {
        String orgId = "org-partly-api";
        ProjectEntity root = seedPartlyPublishedProject(orgId);

        ProjectView view = projectTreeUpdateService.updateWithMilestones(root.getId(),
                partlyPublishedTree(orgId, "Sub One", "Sub Two Renamed", "50000", "45000"));

        assertThat(view.getError()).isEmpty();
        ProjectEntity subTwo = projectRepository.findByParentProjectIdAndProId(root.getId(), "sub-two").orElseThrow();
        assertThat(subTwo.getProjectTitle()).isEqualTo("Sub Two Renamed");
        assertThat(subTwo.getTotalAmount()).isEqualByComparingTo("50000");
        assertThat(milestoneRepository.findByProjectIdAndProId(subTwo.getId(), "ms-two").orElseThrow().getMilestoneAmount())
                .isEqualByComparingTo("45000");
    }

    @Test
    void api_rejectsEditingThePublishedSubProject() {
        String orgId = "org-partly-api-locked";
        ProjectEntity root = seedPartlyPublishedProject(orgId);

        ProjectView view = projectTreeUpdateService.updateWithMilestones(root.getId(),
                partlyPublishedTree(orgId, "Sub One Renamed", "Sub Two", "30000.00", "30000.00"));

        assertThat(view.getError().orElseThrow().getTitle()).isEqualTo(ErrorTitleConstants.SPENDING_EVENT_ALREADY_PUBLISHED);
        assertThat(projectRepository.findByParentProjectIdAndProId(root.getId(), "sub-one").orElseThrow().getProjectTitle())
                .isEqualTo("Sub One");
    }

    @Test
    void eventsFile_fiveTicketScenarios_eachReportsItsOwnDistinctCause() {
        String orgId = "org-ticket-2333-2334";
        when(organisationPublicApi.findByOrganisationId(orgId)).thenReturn(Optional.of(new Organisation()));

        // Seed the structure every scenario but #4 (unknown project) needs: a root with a sub-project
        // (so #3 can prove "milestone belongs under a sub-project"), whose milestone's currency is EUR
        // (so #2 can prove a real mismatch, not just an arbitrary rejection).
        MultipartFile structureFile = new MockMultipartFile("file", "ticket-structure.csv", "text/csv", TICKET_STRUCTURE_CSV.getBytes());
        FundingBulkImportResult structureResult = bulkImportService.importFiles(BulkImportRequest.builder()
                .organisationId(orgId).files(List.of(structureFile)).build());
        assertThat(reasons(structureResult)).as("seed structure").isEmpty();

        // Seed and publish the event that #5's row will collide with.
        MultipartFile publishedSeedFile = new MockMultipartFile("file", "ticket-published-seed.csv", "text/csv", TICKET_PUBLISHED_SEED_CSV.getBytes());
        FundingBulkImportResult publishedSeedResult = bulkImportService.importFiles(BulkImportRequest.builder()
                .organisationId(orgId).files(List.of(publishedSeedFile)).build());
        assertThat(reasons(publishedSeedResult)).as("seed published event").isEmpty();
        String publishedEventId = FundingEventEntity.id(orgId, EventType.FUNDING, "TICKET-PUBLISHED", null,
                "Cardano Foundation", "EUR", null, null, null, null, null, null, LocalDate.of(2026, 6, 1));
        assertThat(spendingEventService.publish(publishedEventId).isRight()).as("publish seed event").isTrue();

        MultipartFile file = new MockMultipartFile("file", "ticket-five-errors.csv", "text/csv", TICKET_FIVE_ERRORS_CSV.getBytes());
        FundingBulkImportResult result = bulkImportService.importFiles(BulkImportRequest.builder()
                .organisationId(orgId).files(List.of(file)).build());

        List<FundingRowError> errors = result.getFiles().get(0).getRowErrors();
        assertThat(errors).hasSize(5);

        // #1 — missing mandatory field (Amount RCY)
        assertThat(errors.get(0).getTitle()).isEqualTo(ErrorTitleConstants.SPEND_FIELDS_REQUIRED);
        assertThat(errors.get(0).getReason()).contains("amountRcy");

        // #2 — mismatch in the project currency; must name the specific project/sub-project involved,
        // not just the milestone, since sub-project/milestone titles aren't unique across projects.
        assertThat(errors.get(1).getTitle()).isEqualTo(ErrorTitleConstants.EVENT_CURRENCY_MISMATCH);
        assertThat(errors.get(1).getReason())
                .contains("USD").contains("EUR")
                .contains("Ticket Sub").contains("Ticket Project");

        // #3 — missing sub-project (incomplete project structure)
        assertThat(errors.get(2).getTitle()).isEqualTo(ErrorTitleConstants.SUBPROJECT_TITLE_REQUIRED);
        assertThat(errors.get(2).getReason()).contains("Ticket Project").contains("Sub Project ID");

        // #4 — project doesn't exist
        assertThat(errors.get(3).getTitle()).isEqualTo(ErrorTitleConstants.PROJECT_REFERENCE_NOT_FOUND);
        assertThat(errors.get(3).getReason()).contains("nonexistent-project");

        // #5 — Funding ID belongs to a published report
        assertThat(errors.get(4).getTitle()).isEqualTo(ErrorTitleConstants.SPENDING_EVENT_ALREADY_PUBLISHED);
        assertThat(errors.get(4).getReason()).contains("TICKET-PUBLISHED").contains("published");

        assertThat(result.getEventsCreated()).isZero();
    }

    // -------------------------------------------------------------------------
    // Projects+Milestones export endpoint — real DB, proves the new derived repository queries
    // (findByOrganisationIdAndParentProjectIsNull / findByOrganisationIdAndProIdInAndParentProjectIsNull)
    // actually resolve correctly, which FundingCsvExportServiceTest's mocked unit tests can't prove.
    // -------------------------------------------------------------------------

    @Test
    void exportProjectsMilestones_reflectsTheRealDbTree_forASeededProject() throws Exception {
        String orgId = "org-export-seeded";
        when(organisationPublicApi.findByOrganisationId(orgId)).thenReturn(Optional.of(new Organisation()));
        // Seeds Project A (proId defaults to its title, its "Project ID" cell is blank) with one
        // sub-project (Sub One / sub-one) carrying two milestones (Milestone One+Two / ms-one/ms-two) —
        // exactly the downloadable template's own shape, see PROJECTS_MILESTONES_TEMPLATE_CSV.
        seedProjectsAndMilestonesTemplate(orgId);

        List<String[]> rows = exportAndParse(orgId, null);

        assertThat(rows).hasSize(3); // header + one row per milestone under Sub One
        assertThat(rows.get(1)).containsExactly("Project A", "Project A", "100000.00", "USD",
                "Sub One", "sub-one", "40000.00", "Milestone One", "ms-one", "20000.00", "2026-06-30");
        assertThat(rows.get(2)).containsExactly("Project A", "Project A", "100000.00", "USD",
                "Sub One", "sub-one", "40000.00", "Milestone Two", "ms-two", "20000.00", "2026-07-15");
    }

    @Test
    void exportProjectsMilestones_withProIds_filtersToJustThoseRoots_realDb() throws Exception {
        String orgId = "org-export-filtered";
        when(organisationPublicApi.findByOrganisationId(orgId)).thenReturn(Optional.of(new Organisation()));
        seedProjectAndMilestone(orgId, "Keep Project", "Keep Milestone");
        seedProjectAndMilestone(orgId, "Skip Project", "Skip Milestone");

        // Both projects' proId default to their own title (their CSV "Project ID" cell was left
        // blank by seedProjectAndMilestone) — filtering to "Keep Project" must exclude "Skip Project"
        // even though both exist in the same organisation.
        List<String[]> rows = exportAndParse(orgId, List.of("Keep Project"));

        assertThat(rows).hasSize(2); // header + Keep Project's one milestone row
        assertThat(rows.get(1)[0]).isEqualTo("Keep Project");
        assertThat(rows.get(1)[8]).isEqualTo("ms-keep-milestone");
    }

    private List<String[]> exportAndParse(String orgId, List<String> proIds) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        fundingCsvExportService.writeProjectsMilestonesExport(orgId, proIds, Pageable.unpaged(), out);
        try (CSVReader reader = new CSVReader(new StringReader(out.toString()))) {
            return reader.readAll();
        }
    }

    @Configuration
    @EnableAutoConfiguration
    @ComponentScan(basePackages = {
            "org.cardanofoundation.lob.app.funding",
            // AuthenticationUserService (MilestoneService, ProjectService, ...) and ClamAVService
            // (the AntiVirusScanner CsvParser needs). ClamAV defaults to disabled, so no real AV
            // daemon is needed.
            "org.cardanofoundation.lob.app.support.security",
            // CsvParser<T> must come from a component scan (not a @Bean factory method returning some
            // concrete CsvParser<Object>): Spring only does its lenient "unresolved generic matches any
            // requested parameterization" autowiring for a scanned class whose own generic is left
            // unresolved, not for a @Bean method whose declared return type fixes the parameter.
            "org.cardanofoundation.lob.app.organisation.service.csv"
    }, excludeFilters = {
            @Filter(type = FilterType.ASSIGNABLE_TYPE, classes = EventPublishJob.class),
            // org.cardanofoundation.lob.app.funding.e2e (this package) is itself under the
            // org.cardanofoundation.lob.app.funding scan root above, so without this exclusion this
            // scan also picks up every OTHER e2e test's own nested @Configuration TestConfig (e.g.
            // FundingCascadeDeleteE2ETest.TestConfig) and double-registers its repository beans in
            // this context — mirror this exclusion in any new e2e test class added under this package.
            @Filter(type = FilterType.REGEX, pattern = "org\\.cardanofoundation\\.lob\\.app\\.funding\\.e2e\\..*")
    })
    // EventPublishJob is unrelated to the bulk-import flow under test and needs the *concrete*
    // OrganisationPublicApi (vs. everything else here, which needs the OrganisationPublicApiIF
    // interface) — mocking both would make every interface-typed injection point ambiguous.
    @EnableJpaRepositories(basePackages = "org.cardanofoundation.lob.app.funding.repository")
    @EntityScan(basePackages = {
            "org.cardanofoundation.lob.app.funding.domain.entity",
            // RevInfoEntity: a custom @RevisionEntity with allocationSize=1 matching revinfo_seq's
            // actual DB increment — without it in scope, Envers falls back to DefaultRevisionEntity
            // (allocationSize=50), which mismatches the sequence and fails Hibernate SessionFactory
            // bootstrap.
            "org.cardanofoundation.lob.app.support.spring_audit.internal"
    })
    static class TestConfig {
    }
}
