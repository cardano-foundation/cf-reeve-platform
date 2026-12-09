package org.cardanofoundation.lob.app.blockchain_publisher.service.event_handle;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import org.flywaydb.core.Flyway;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.cardanofoundation.lob.app.accounting_reporting_core.domain.core.Organisation;
import org.cardanofoundation.lob.app.accounting_reporting_core.domain.core.Transaction;
import org.cardanofoundation.lob.app.accounting_reporting_core.domain.core.TransactionType;
import org.cardanofoundation.lob.app.accounting_reporting_core.domain.event.ledger.TransactionLedgerUpdateCommand;
import org.cardanofoundation.lob.app.blockchain_publisher.config.JaversConfig;
import org.cardanofoundation.lob.app.blockchain_publisher.config.JpaConfig;
import org.cardanofoundation.lob.app.blockchain_publisher.config.TimeConfig;
import org.cardanofoundation.lob.app.blockchain_publisher.domain.entity.txs.TransactionEntity;
import org.cardanofoundation.lob.app.blockchain_publisher.repository.ReportEntityRepository;
import org.cardanofoundation.lob.app.blockchain_publisher.repository.TransactionEntityRepository;
import org.cardanofoundation.lob.app.blockchain_publisher.service.publish.CardanoDispatcher;
import org.cardanofoundation.lob.app.blockchain_publisher.service.publish.CardanoStatusWatcher;
import org.cardanofoundation.lob.app.blockchain_publisher.service.publish.module.authbegin.AuthBeginL1TransactionCreator;
import org.cardanofoundation.lob.app.blockchain_publisher.service.publish.module.document.DocumentL1TransactionCreator;
import org.cardanofoundation.lob.app.blockchain_publisher.service.publish.module.report.API3L1TransactionCreator;
import org.cardanofoundation.lob.app.blockchain_publisher.service.publish.module.spendingevent.SpendingEventL1TransactionCreator;
import org.cardanofoundation.lob.app.blockchain_publisher.service.publish.module.transaction.API1L1TransactionCreator;
import org.cardanofoundation.lob.app.blockchain_publisher.service.transation_submit.BlockchainTransactionSubmissionService;
import org.cardanofoundation.lob.app.blockchain_publisher.service.transation_submit.TransactionSubmissionService;
import org.cardanofoundation.lob.app.support.modulith.EventMetadata;


@SpringBootTest(classes = {JaversConfig.class, TimeConfig.class, JpaConfig.class})
@TestPropertySource(properties = "spring.main.allow-bean-definition-overriding=true")
@EnableAutoConfiguration
@ContextConfiguration(classes = TestContainerConfig.class)
@ComponentScan(basePackages = {"org.cardanofoundation.lob.app.blockchain_publisher","org.cardanofoundation.lob.app.organisation","org.cardanofoundation.lob.app.blockchain_reader","org.cardanofoundation.lob.app.support.security", "org.cardanofoundation.lob.app.support.database"})
class BlockchainPublisherServiceDuplicateEventsTest {

    @Autowired
    private BlockchainPublisherEventHandler blockchainPublisherEventHandler;
    @Autowired
    private TransactionEntityRepository transactionEntityRepository;
    @Autowired
    private ReportEntityRepository reportEntityRepository;
    @MockitoBean
    private CardanoDispatcher cardanoDispatcher;
    @MockitoBean
    private CardanoStatusWatcher cardanoStatusWatcher;
    @MockitoBean
    private BlockchainTransactionSubmissionService blockchainTransactionSubmissionService;
    @MockitoBean
    private TransactionSubmissionService transactionSubmissionService;
    @MockitoBean
    private API1L1TransactionCreator api1L1TransactionCreator;
    @MockitoBean
    private API3L1TransactionCreator api3L1TransactionCreator;
    @MockitoBean
    private SpendingEventL1TransactionCreator spendingEventL1TransactionCreator;
    @MockitoBean
    private DocumentL1TransactionCreator documentL1TransactionCreator;
    @MockitoBean
    private AuthBeginL1TransactionCreator authBeginL1TransactionCreator;


    @BeforeEach
    public void clearDatabase(@Autowired Flyway flyway){
        flyway.clean();
        flyway.migrate();
    }

    @Test
    void testHandleLedgerUpdateCommand_duplicateEvents() {
        TransactionLedgerUpdateCommand command = TransactionLedgerUpdateCommand.create(EventMetadata.create("test", "test"), "orgId",
                Set.of(Transaction.builder()
                        .id(String.format("%-64s", "txId"))
                                .internalTransactionNumber("internalTxNumber")
                                .entryDate(LocalDate.now())
                                .transactionType(TransactionType.BillCredit)
                                .batchId("batchId")
                                .organisation(Organisation.builder()
                                        .id("orgId")
                                        .name(Optional.of("orgName"))
                                        .countryCode(Optional.of("CH"))
                                        .taxIdNumber(Optional.of("taxIDNumber"))
                                        .currencyId("ISO_4217:CHF")
                                        .build())
                                .accountingPeriod(YearMonth.now())
                .build()));
        blockchainPublisherEventHandler.handleLedgerUpdateCommand(command);
        blockchainPublisherEventHandler.handleLedgerUpdateCommand(command);

        List<TransactionEntity> allEntities = transactionEntityRepository.findAll();
        Assertions.assertEquals(1, allEntities.size());
    }

    @Test
    void attestedReport_survivesTheJsonbColumnRoundTrip() {
        org.cardanofoundation.lob.app.blockchain_common.domain.events.AttestedPublishBatch batch =
                new org.cardanofoundation.lob.app.blockchain_common.domain.events.AttestedPublishBatch("set-1", 1, 3,
                        "Eroot", List.of("Esib0", "Esib2"), "1447", "a1636b6579", "Eaid", "Esaid", "3");
        org.cardanofoundation.lob.app.blockchain_publisher.domain.entity.reports.ReportEntity report =
                org.cardanofoundation.lob.app.blockchain_publisher.domain.entity.reports.ReportEntity.builder()
                        .id("report-attested-1")
                        .organisationId("orgId")
                        .reportTemplateType(org.cardanofoundation.lob.app.reporting.model.enums.ReportTemplateType.BALANCE_SHEET)
                        .reportTemplateVer(1L)
                        .reportVer(1L)
                        .intervalType(org.cardanofoundation.lob.app.reporting.model.enums.IntervalType.YEAR)
                        .period((short) 1)
                        .year((short) 2025)
                        .dataMode(org.cardanofoundation.lob.app.reporting.model.enums.DataMode.SYSTEM)
                        .reportData(java.util.Map.of())
                        .attestation(batch)
                        .build();

        reportEntityRepository.saveAndFlush(report);

        Assertions.assertEquals(Optional.of(batch),
                reportEntityRepository.findById("report-attested-1").orElseThrow().getAttestation());
    }

}
