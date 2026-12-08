package org.cardanofoundation.lob.app.blockchain_publisher.service.publish.module.report;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;

import org.springframework.core.io.ClassPathResource;
import org.springframework.http.ProblemDetail;

import co.nstant.in.cbor.model.DataItem;
import co.nstant.in.cbor.model.Map;
import co.nstant.in.cbor.model.UnicodeString;
import co.nstant.in.cbor.model.UnsignedInteger;
import com.bloxbean.cardano.client.account.Account;
import com.bloxbean.cardano.client.backend.api.BackendService;
import com.bloxbean.cardano.client.common.cbor.CborSerializationUtil;
import com.bloxbean.cardano.client.metadata.Metadata;
import com.bloxbean.cardano.client.metadata.helper.MetadataToJsonNoSchemaConverter;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import id.veridian.signify.cesr.Diger;
import id.veridian.signify.cesr.args.RawArgs;
import id.veridian.signify.cesr.util.CoreUtil;
import io.vavr.control.Either;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.cardanofoundation.lob.app.blockchain_common.domain.CardanoNetwork;
import org.cardanofoundation.lob.app.blockchain_common.domain.ChainTip;
import org.cardanofoundation.lob.app.blockchain_common.domain.LedgerDispatchStatus;
import org.cardanofoundation.lob.app.blockchain_common.domain.events.AttestedPublishBatch;
import org.cardanofoundation.lob.app.blockchain_common.service_assistance.Cip170MetadataFactory;
import org.cardanofoundation.lob.app.blockchain_common.service_assistance.JsonSchemaMetadataChecker;
import org.cardanofoundation.lob.app.blockchain_common.service_assistance.PublishingSetMerkle;
import org.cardanofoundation.lob.app.blockchain_publisher.domain.core.API3BlockchainTransaction;
import org.cardanofoundation.lob.app.blockchain_publisher.domain.entity.reports.ReportCoSignatureEntity;
import org.cardanofoundation.lob.app.blockchain_publisher.domain.entity.reports.ReportEntity;
import org.cardanofoundation.lob.app.blockchain_publisher.service.BlockchainPublishStatusMapper;
import org.cardanofoundation.lob.app.blockchain_publisher.service.converter.ReportConverter;
import org.cardanofoundation.lob.app.blockchain_reader.BlockchainReaderPublicApiIF;
import org.cardanofoundation.lob.app.keri_attestation.publishing_set.FrozenBatch;
import org.cardanofoundation.lob.app.keri_attestation.publishing_set.PublishingSetContext;
import org.cardanofoundation.lob.app.keri_attestation.service.RemotesignRequestFactory;
import org.cardanofoundation.lob.app.organisation.OrganisationPublicApiIF;
import org.cardanofoundation.lob.app.organisation.domain.entity.Organisation;
import org.cardanofoundation.lob.app.reporting.dto.events.PublishReportEvent;
import org.cardanofoundation.lob.app.reporting.model.entity.ReportFieldEntity;
import org.cardanofoundation.lob.app.reporting.model.entity.ReportTemplateEntity;
import org.cardanofoundation.lob.app.reporting.model.entity.ReportTemplateFieldEntity;
import org.cardanofoundation.lob.app.reporting.model.enums.DataMode;
import org.cardanofoundation.lob.app.reporting.model.enums.IntervalType;
import org.cardanofoundation.lob.app.reporting.model.enums.ReportTemplateType;
import org.cardanofoundation.lob.app.reporting.repository.ReportingRepository;
import org.cardanofoundation.lob.app.reporting.service.attestation.ReportPublishingSetModule;

/**
 * The whole attested-report path across both tiers, without Spring or a chain:
 * <ol>
 *   <li>API tier: {@link ReportPublishingSetModule} freezes the report's manifest (K = 1);</li>
 *   <li>the wallet anchors the remotesign payload over the set's Merkle root (simulated: we compute the
 *       payload SAID exactly as {@link RemotesignRequestFactory} does for the real ceremony);</li>
 *   <li>the batch rides on {@link PublishReportEvent} into the publisher's {@link ReportConverter};</li>
 *   <li>{@link API3L1TransactionCreator} verifies it and builds the Cardano transaction metadata.</li>
 * </ol>
 * Then the checks a third-party verifier would run on that metadata alone.
 */
class AttestedReportRoundTripTest {

    private static final String ORG_ID = "75f95560c1d883ee7628993da5adf725a5d97a13929fd4f477be0faf5020ca94";
    private static final String SET_ID = "8a1a3c1e-0000-4000-8000-000000000001";
    private static final Instant CLICK = Instant.parse("2026-11-25T10:15:30Z");
    private static final String WALLET_AID = "EKYLUMmNPZeEs77Zvclf0bSN5IN-mLfLpx2ySb-HDlk4";
    private static final String KEL_SEQUENCE = "3";

    private final RemotesignRequestFactory remotesign = new RemotesignRequestFactory();
    private org.cardanofoundation.lob.app.reporting.model.entity.ReportEntity report;
    private ReportPublishingSetModule reportModule;
    private CapturingCreator creator;

    /** Captures the metadata instead of building and signing a real Cardano transaction. */
    static class CapturingCreator extends API3L1TransactionCreator {
        Metadata captured;

        CapturingCreator(BlockchainReaderPublicApiIF reader, JsonSchemaMetadataChecker checker) {
            super(mock(BackendService.class), null, reader, checker, new Account(), 1447, false, false,
                    Optional.empty(), 1, new Cip170MetadataFactory(), new RemotesignRequestFactory());
        }

        @Override
        protected byte[] serialiseTransaction(Metadata metadata) {
            this.captured = metadata;
            return new byte[] {1};
        }
    }

    @BeforeEach
    void setUp() {
        ReportTemplateEntity template = ReportTemplateEntity.builder()
                .id("template-1").organisationId(ORG_ID).name("Balance sheet")
                .reportTemplateType(ReportTemplateType.BALANCE_SHEET).ver(1L).dataMode(DataMode.SYSTEM)
                .reportStandard("IFRS")
                .build();

        ReportFieldEntity cash = leaf("Cash", 0, new BigDecimal("1234.50"));
        ReportFieldEntity receivables = leaf("Trade Receivables", 1, new BigDecimal("99.999999999"));
        ReportFieldEntity currentAssets = new ReportFieldEntity();
        currentAssets.setFieldTemplate(ReportTemplateFieldEntity.builder().id(10L).name("Current Assets").fieldOrder(0).build());
        currentAssets.setChildFields(new ArrayList<>(List.of(cash, receivables)));

        report = new org.cardanofoundation.lob.app.reporting.model.entity.ReportEntity();
        report.setId("report-1");
        report.setOrganisationId(ORG_ID);
        report.setReportTemplate(template);
        report.setVer(2L);
        report.setIntervalType(IntervalType.YEAR);
        report.setPeriod((short) 1);
        report.setYear((short) 2025);
        report.setDataMode(DataMode.SYSTEM);
        report.setReadyToPublish(true);
        report.setLedgerDispatchStatus(LedgerDispatchStatus.NOT_DISPATCHED);
        report.setFields(new ArrayList<>(List.of(currentAssets)));

        ReportingRepository reportRepository = mock(ReportingRepository.class);
        when(reportRepository.findByOrganisationIdAndId(ORG_ID, "report-1")).thenReturn(Optional.of(report));
        OrganisationPublicApiIF organisationApi = mock(OrganisationPublicApiIF.class);
        when(organisationApi.findByOrganisationId(ORG_ID)).thenReturn(Optional.of(Organisation.builder()
                .id(ORG_ID).name("Acme Foundation").taxIdNumber("CHE-123.456.789").countryCode("CH")
                .currencyId("ISO_4217:CHF").build()));
        reportModule = new ReportPublishingSetModule(reportRepository, organisationApi,
                mock(org.cardanofoundation.lob.app.reporting.service.attestation.ReportAttestedPublisher.class),
                allowAll());

        BlockchainReaderPublicApiIF reader = mock(BlockchainReaderPublicApiIF.class);
        when(reader.getChainTip()).thenReturn(Either.right(ChainTip.builder().absoluteSlot(777L)
                .network(CardanoNetwork.PREPROD).isSynced(true).build()));
        JsonSchemaMetadataChecker checker = new JsonSchemaMetadataChecker(new ObjectMapper());
        checker.setMetadataSchemaResource(new ClassPathResource("api3_lob_blockchain_transaction_metadata_schema.json"));
        checker.setEnableChecker(true);
        creator = new CapturingCreator(reader, checker);
    }

    private static ReportFieldEntity leaf(String name, int order, BigDecimal value) {
        ReportFieldEntity field = new ReportFieldEntity();
        field.setFieldTemplate(ReportTemplateFieldEntity.builder().id((long) name.hashCode()).name(name).fieldOrder(order).build());
        field.setValue(value);
        return field;
    }

    /** API tier, prepare + the wallet: one frozen batch and the payload SAID the wallet would anchor. */
    private AttestedPublishBatch freezeAndSign() {
        FrozenBatch batch = reportModule.freezeBatches(ORG_ID, List.of("report-1"),
                new PublishingSetContext(SET_ID, CLICK)).get().getFirst();
        String root = PublishingSetMerkle.root(List.of(PublishingSetMerkle.leafDigest(batch.metadataCbor())));
        String payloadSaid = (String) remotesign.anchorRequestKed(WALLET_AID, "1447", root).get("d");

        return new AttestedPublishBatch(SET_ID, 0, 1, root, PublishingSetMerkle.path(
                List.of(PublishingSetMerkle.leafDigest(batch.metadataCbor())), 0), "1447",
                HexFormat.of().formatHex(batch.metadataCbor()), WALLET_AID, payloadSaid, KEL_SEQUENCE);
    }

    /** reporting -> event -> publisher entity, as BlockchainPublisherService#storeReportsForDispatchLater does. */
    private ReportEntity toPublisherEntity(AttestedPublishBatch attestation) {
        PublishReportEvent event = PublishReportEvent.fromEntity(report);
        event.setAttestation(attestation);

        return new ReportConverter(mock(BlockchainPublishStatusMapper.class)).convertToDbDetached(event);
    }

    @Test
    void freezingIsDeterministic() {
        PublishingSetContext context = new PublishingSetContext(SET_ID, CLICK);

        byte[] first = reportModule.freezeBatches(ORG_ID, List.of("report-1"), context).get().getFirst().metadataCbor();
        byte[] second = reportModule.freezeBatches(ORG_ID, List.of("report-1"), context).get().getFirst().metadataCbor();

        assertThat(second).isEqualTo(first);
    }

    @Test
    void attestedReport_publishesTheSignedBytesVerbatim_withTheSameAttestUnder170AsADocument() throws Exception {
        AttestedPublishBatch attestation = freezeAndSign();

        Either<ProblemDetail, API3BlockchainTransaction> tx = creator.pullBlockchainTransaction(toPublisherEntity(attestation));

        assertThat(tx.isRight()).as("problem: %s", tx.isLeft() ? tx.getLeft() : null).isTrue();
        Map onChain = creator.captured.getData();

        // 1447: exactly the frozen bytes
        DataItem report1447 = onChain.get(new UnsignedInteger(1447));
        assertThat(HexFormat.of().formatHex(CborSerializationUtil.serialize(report1447)))
                .isEqualTo(attestation.metadataCborHex());

        // 170: the plain CIP-170 ATTEST record, built by the same factory method as a document's
        Map attest = (Map) onChain.get(new UnsignedInteger(170));
        assertThat(text(attest, "t")).isEqualTo("ATTEST");
        assertThat(text(attest, "i")).isEqualTo(WALLET_AID);
        assertThat(text(attest, "s")).isEqualTo(KEL_SEQUENCE);
        assertThat(text(attest, "d")).isEqualTo(attestation.payloadSaid());
        assertThat(attest.getKeys()).extracting(key -> ((UnicodeString) key).getString())
                .containsExactlyInAnyOrder("t", "i", "s", "d", "v");
        assertThat(CborSerializationUtil.serialize(attest)).isEqualTo(CborSerializationUtil.serialize(
                new Cip170MetadataFactory().attestMap(WALLET_AID, attestation.payloadSaid(), KEL_SEQUENCE).getMap()));

        // With one batch the signed root is this tx's own CIP-170 digest of its 1447 value
        assertThat(attestation.root()).isEqualTo(cip170Digest(CborSerializationUtil.serialize(report1447)));

        // The attested header: nothing decided at dispatch, what the signer vouches for instead
        JsonNode manifest = new ObjectMapper().readTree(
                MetadataToJsonNoSchemaConverter.cborBytesToJson(CborSerializationUtil.serialize(report1447)));
        assertThat(manifest.at("/metadata/version").asText()).isEqualTo("2.0");
        assertThat(manifest.at("/metadata/module").asText()).isEqualTo("REPORT");
        assertThat(manifest.at("/metadata/set_id").asText()).isEqualTo(SET_ID);
        assertThat(manifest.at("/metadata/submitted_at").asText()).isEqualTo("2026-11-25T10:15:30Z");
        assertThat(manifest.at("/metadata/creation_slot").isMissingNode()).isTrue();
        assertThat(manifest.at("/metadata/timestamp").isMissingNode()).isTrue();
        assertThat(manifest.at("/standard").asText()).isEqualTo("IFRS");
        assertThat(manifest.at("/data/current_assets/cash/v").asText()).isEqualTo("1234.5");
    }

    @Test
    void aThirdPartyCanVerifyTheTransactionFromItsOwnMetadata() throws Exception {
        AttestedPublishBatch attestation = freezeAndSign();
        creator.pullBlockchainTransaction(toPublisherEntity(attestation));
        Map onChain = creator.captured.getData();

        // What an indexer does for a document today, with nothing but the transaction (+ the signer's KEL):
        // CIP-170 digest of the 1447 value -> the remotesign payload over it -> its SAID must be 170.d.
        byte[] bytes1447 = CborSerializationUtil.serialize(onChain.get(new UnsignedInteger(1447)));
        Map attest = (Map) onChain.get(new UnsignedInteger(170));

        Object said = remotesign.anchorRequestKed(text(attest, "i"), "1447", cip170Digest(bytes1447)).get("d");
        // ...and the signer's KEL at sequence s must hold a seal with this SAID (KelAnchorVerifier).
        assertThat(said).isEqualTo(text(attest, "d"));
    }

    // --- multi-signature (LOB-2461): one extra transaction per co-signer, same bytes, their own 170 ---

    private static final String COSIGNER_AID = "EDq8mZcWotJVGnh7NPCov7j0_fIeoGAkeswIJXVu0_AZ";

    /** The first signer's batch, carrying a co-signer who anchored the same root in their own KEL. */
    private AttestedPublishBatch freezeAndSignByTwo() {
        AttestedPublishBatch first = freezeAndSign();
        String coSignerSaid = (String) remotesign.anchorRequestKed(COSIGNER_AID, "1447", first.root()).get("d");

        return new AttestedPublishBatch(first.setId(), 0, 1, first.root(), first.merklePath(), "1447",
                first.metadataCborHex(), first.aid(), first.payloadSaid(), first.kelSequence(),
                List.of(new AttestedPublishBatch.CoSignature(COSIGNER_AID, coSignerSaid, "5")));
    }

    @Test
    void coSignerCopy_publishesTheSameBytes_withTheCoSignersOwnAttest_verifiableOnItsOwn() throws Exception {
        AttestedPublishBatch batch = freezeAndSignByTwo();
        ReportEntity reportTx = toPublisherEntity(batch);
        ReportCoSignatureEntity copy = ReportCoSignatureEntity.of(ORG_ID, reportTx.getId(), batch,
                batch.coSignatures().getFirst());

        Either<ProblemDetail, API3BlockchainTransaction> tx = creator.pullAttestedBlockchainTransaction(
                copy.getReportId(), copy.getAttestation());

        assertThat(tx.isRight()).as("problem: %s", tx.isLeft() ? tx.getLeft() : null).isTrue();
        Map onChain = creator.captured.getData();
        byte[] bytes1447 = CborSerializationUtil.serialize(onChain.get(new UnsignedInteger(1447)));
        // the indexer groups by the report's own fields, so the copy must be byte-identical
        assertThat(HexFormat.of().formatHex(bytes1447)).isEqualTo(batch.metadataCborHex());
        Map attest = (Map) onChain.get(new UnsignedInteger(170));
        assertThat(text(attest, "i")).isEqualTo(COSIGNER_AID);
        assertThat(text(attest, "s")).isEqualTo("5");
        // the same third-party check as the report tx, from this transaction alone (+ the co-signer's KEL)
        assertThat(remotesign.anchorRequestKed(text(attest, "i"), "1447", cip170Digest(bytes1447)).get("d"))
                .isEqualTo(text(attest, "d"));
        assertThat(copy.getAttestation().coSignatures()).isEmpty();
        assertThat(copy.getL1SubmissionData()).get().extracting(l1 -> l1.getPublishStatus().orElseThrow())
                .isEqualTo(org.cardanofoundation.lob.app.blockchain_publisher.domain.core.BlockchainPublishStatus.STORED);
    }

    @Test
    void coSignerCopy_isIdempotentPerSetAndSigner() {
        AttestedPublishBatch batch = freezeAndSignByTwo();
        AttestedPublishBatch.CoSignature coSigner = batch.coSignatures().getFirst();

        assertThat(ReportCoSignatureEntity.of(ORG_ID, "report-1", batch, coSigner).getId())
                .isEqualTo(ReportCoSignatureEntity.idFor(SET_ID, COSIGNER_AID))
                .isNotEqualTo(ReportCoSignatureEntity.idFor(SET_ID, WALLET_AID));
    }

    @Test
    void coSignerWhoAnchoredAnotherRoot_isRefused() {
        AttestedPublishBatch signed = freezeAndSign();
        String otherSaid = (String) remotesign.anchorRequestKed(COSIGNER_AID, "1447",
                PublishingSetMerkle.leafDigest(new byte[] {42})).get("d");
        AttestedPublishBatch copy = signed.forCoSigner(new AttestedPublishBatch.CoSignature(COSIGNER_AID, otherSaid, "5"));

        Either<ProblemDetail, API3BlockchainTransaction> tx = creator.pullAttestedBlockchainTransaction("report-1", copy);

        assertThat(tx.getLeft().getTitle()).isEqualTo("ATTESTED_MANIFEST_MISMATCH");
        assertThat(creator.captured).isNull();
    }

    @Test
    void batch_withCoSignatures_survivesTheEventAndJsonbRoundTrip_andOldJsonHasNone() throws Exception {
        ObjectMapper json = new ObjectMapper();
        AttestedPublishBatch batch = freezeAndSignByTwo();

        assertThat(json.readValue(json.writeValueAsString(batch), AttestedPublishBatch.class)).isEqualTo(batch);

        com.fasterxml.jackson.databind.node.ObjectNode old = json.valueToTree(batch);
        old.remove("coSignatures");
        assertThat(json.treeToValue(old, AttestedPublishBatch.class).coSignatures()).isEmpty();
    }

    @Test
    void reportChangedAfterSigning_isDetectedAtPrepareRecheck() {
        PublishingSetContext context = new PublishingSetContext(SET_ID, CLICK);
        byte[] signed = reportModule.freezeBatches(ORG_ID, List.of("report-1"), context).get().getFirst().metadataCbor();

        report.getFields().getFirst().getChildFields().getFirst().setValue(new BigDecimal("1234.51"));
        byte[] now = reportModule.freezeBatches(ORG_ID, List.of("report-1"), context).get().getFirst().metadataCbor();

        // PublishingSetService#consumeSigned compares these and refuses with ATTESTED_CONTENT_CHANGED
        assertThat(now).isNotEqualTo(signed);
    }

    @Test
    void tamperedFrozenBytes_areRefusedBeforeAnythingIsSubmitted() {
        AttestedPublishBatch signed = freezeAndSign();
        String tamperedHex = signed.metadataCborHex().replace(
                HexFormat.of().formatHex("1234.5".getBytes()), HexFormat.of().formatHex("9234.5".getBytes()));
        assertThat(tamperedHex).isNotEqualTo(signed.metadataCborHex());
        AttestedPublishBatch tampered = new AttestedPublishBatch(signed.setId(), 0, 1, signed.root(), signed.merklePath(),
                "1447", tamperedHex, signed.aid(), signed.payloadSaid(), signed.kelSequence());

        Either<ProblemDetail, API3BlockchainTransaction> tx = creator.pullBlockchainTransaction(toPublisherEntity(tampered));

        assertThat(tx.getLeft().getTitle()).isEqualTo("ATTESTED_MANIFEST_MISMATCH");
        assertThat(creator.captured).isNull();
    }

    @Test
    void anAnchorForAnotherRoot_isRefused() {
        AttestedPublishBatch signed = freezeAndSign();
        String otherSaid = (String) remotesign.anchorRequestKed(WALLET_AID, "1447",
                PublishingSetMerkle.leafDigest(new byte[] {42})).get("d");
        AttestedPublishBatch forged = new AttestedPublishBatch(signed.setId(), 0, 1, signed.root(), signed.merklePath(),
                "1447", signed.metadataCborHex(), signed.aid(), otherSaid, signed.kelSequence());

        Either<ProblemDetail, API3BlockchainTransaction> tx = creator.pullBlockchainTransaction(toPublisherEntity(forged));

        assertThat(tx.getLeft().getTitle()).isEqualTo("ATTESTED_MANIFEST_MISMATCH");
        assertThat(creator.captured).isNull();
    }

    @Test
    void aBatchOfALargerSet_isRefused_untilCip170HasAFormForIt() {
        // Event sets / ledger batches (K > 1): CIP-170 ATTEST carries one digest per tx, so a batch has no
        // on-chain way to show its Merkle path yet (format spike). The publisher refuses instead of guessing.
        byte[] mine = reportModule.freezeBatches(ORG_ID, List.of("report-1"), new PublishingSetContext(SET_ID, CLICK))
                .get().getFirst().metadataCbor();
        List<String> leaves = List.of(PublishingSetMerkle.leafDigest(new byte[] {1}),
                PublishingSetMerkle.leafDigest(mine), PublishingSetMerkle.leafDigest(new byte[] {3}));
        String root = PublishingSetMerkle.root(leaves);
        String payloadSaid = (String) remotesign.anchorRequestKed(WALLET_AID, "1447", root).get("d");
        AttestedPublishBatch batch = new AttestedPublishBatch(SET_ID, 1, 3, root, PublishingSetMerkle.path(leaves, 1),
                "1447", HexFormat.of().formatHex(mine), WALLET_AID, payloadSaid, KEL_SEQUENCE);

        Either<ProblemDetail, API3BlockchainTransaction> tx = creator.pullBlockchainTransaction(toPublisherEntity(batch));

        assertThat(tx.getLeft().getTitle()).isEqualTo("ATTESTED_MANIFEST_MISMATCH");
        assertThat(creator.captured).isNull();
    }

    /** CIP-170: Blake3-256 of the label's CBOR value, CESR qb64. */
    private static String cip170Digest(byte[] cbor) {
        return new Diger(RawArgs.builder().raw(CoreUtil.blake3_256(cbor, 32)).build()).getQb64();
    }

    @Test
    void plainReport_stillValidatesAgainstTheWidenedSchema() throws Exception {
        JsonSchemaMetadataChecker checker = new JsonSchemaMetadataChecker(new ObjectMapper());
        checker.setMetadataSchemaResource(new ClassPathResource("api3_lob_blockchain_transaction_metadata_schema.json"));
        checker.setEnableChecker(true);
        String legacy = """
                {"metadata":{"creation_slot":1,"timestamp":"2026-01-01T00:00:00Z","version":"1.3"},
                 "org":{"id":"o","name":"n","tax_id_number":"t","currency_id":"ISO_4217:CHF","country_code":"CH"},
                 "type":"REPORT","subType":"BALANCE_SHEET","interval":"YEAR","year":"2025","mode":"SYSTEM",
                 "ver":1,"period":1,"data":{"cash":{"v":"1","_o":0}}}""";
        String neither = legacy.replace("\"creation_slot\":1,\"timestamp\":\"2026-01-01T00:00:00Z\",", "");

        assertThat(checker.checkTransactionMetadata(legacy)).isTrue();
        assertThat(checker.checkTransactionMetadata(neither)).isFalse();
    }

    private static String text(Map map, String key) {
        return ((UnicodeString) map.get(new UnicodeString(key))).getString();
    }

    private static org.cardanofoundation.lob.app.support.security.access.PermissionChecker allowAll() {
        var permissions = mock(org.cardanofoundation.lob.app.support.security.access.PermissionChecker.class);
        when(permissions.can(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString())).thenReturn(true);
        return permissions;
    }
}
