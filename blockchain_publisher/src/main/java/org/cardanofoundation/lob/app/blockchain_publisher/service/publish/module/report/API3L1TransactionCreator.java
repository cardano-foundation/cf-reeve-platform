package org.cardanofoundation.lob.app.blockchain_publisher.service.publish.module.report;

import static org.springframework.http.HttpStatus.CONFLICT;
import static org.springframework.http.HttpStatus.INTERNAL_SERVER_ERROR;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;

import jakarta.annotation.PostConstruct;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;

import co.nstant.in.cbor.model.DataItem;
import co.nstant.in.cbor.model.Map;
import com.bloxbean.cardano.client.account.Account;
import com.bloxbean.cardano.client.api.model.Amount;
import com.bloxbean.cardano.client.backend.api.BackendService;
import com.bloxbean.cardano.client.common.cbor.CborSerializationUtil;
import com.bloxbean.cardano.client.exception.CborSerializationException;
import com.bloxbean.cardano.client.function.helper.SignerProviders;
import com.bloxbean.cardano.client.metadata.Metadata;
import com.bloxbean.cardano.client.metadata.MetadataBuilder;
import com.bloxbean.cardano.client.metadata.MetadataMap;
import com.bloxbean.cardano.client.metadata.cbor.CBORMetadataMap;
import com.bloxbean.cardano.client.metadata.helper.MetadataToJsonNoSchemaConverter;
import com.bloxbean.cardano.client.quicktx.QuickTxBuilder;
import com.bloxbean.cardano.client.quicktx.Tx;
import io.vavr.control.Either;

import org.cardanofoundation.lob.app.blockchain_common.domain.events.AttestedPublishBatch;
import org.cardanofoundation.lob.app.blockchain_common.service_assistance.Cip170MetadataFactory;
import org.cardanofoundation.lob.app.blockchain_common.service_assistance.MetadataChecker;
import org.cardanofoundation.lob.app.blockchain_common.service_assistance.PublishingSetMerkle;
import org.cardanofoundation.lob.app.blockchain_publisher.domain.core.API3BlockchainTransaction;
import org.cardanofoundation.lob.app.blockchain_publisher.domain.core.SerializedCardanoL1Transaction;
import org.cardanofoundation.lob.app.blockchain_publisher.domain.entity.reports.ReportEntity;
import org.cardanofoundation.lob.app.blockchain_publisher.service.KeriService;
import org.cardanofoundation.lob.app.blockchain_reader.BlockchainReaderPublicApiIF;
import org.cardanofoundation.lob.app.keri_attestation.service.RemotesignRequestFactory;

@RequiredArgsConstructor
@Slf4j
public class API3L1TransactionCreator {

    private final BackendService backendService;
    private final API3MetadataSerialiser api3MetadataSerialiser;
    private final BlockchainReaderPublicApiIF blockchainReaderPublicApi;
    private final MetadataChecker jsonSchemaMetadataChecker;
    private final Account organiserAccount;

    private final int metadataLabel;
    private final boolean debugStoreOutputTx;
    private final boolean keriEnabled;
    private final Optional<KeriService> keriService;
    private final int keriMetadataLabel;
    /** Both only used for reports published with a vLEI attestation. */
    private final Cip170MetadataFactory cip170MetadataFactory;
    private final RemotesignRequestFactory remotesignRequestFactory;

    /** Label the CIP-170 ATTEST map is published under. Fixed by CIP-170. */
    private static final int CIP170_ATTEST_METADATA_TAG = 170;

    private String runId;

    @PostConstruct
    public void init() {
        log.info("API3L1TransactionCreator::metadata label: {}", metadataLabel);
        log.info("API3L1TransactionCreator::debug store output tx: {}", debugStoreOutputTx);

        runId = UUID.randomUUID().toString();
        log.info("API3L1TransactionCreator::runId: {}", runId);

        log.info("API3L1TransactionCreator is initialised.");
    }

    public Either<ProblemDetail, API3BlockchainTransaction> pullBlockchainTransaction(
            ReportEntity reportEntity) {
        if (reportEntity.getAttestation().isPresent()) {
            return pullAttestedBlockchainTransaction(reportEntity.getId(), reportEntity.getAttestation().get());
        }

        return blockchainReaderPublicApi.getChainTip().flatMap(chainTip -> {
            MetadataMap metadataMap = api3MetadataSerialiser.serialiseToMetadataMap(reportEntity,
                    chainTip.getAbsoluteSlot());
            return handleTransactionCreation(metadataMap, chainTip.getAbsoluteSlot());
        });
    }

    /**
     * A report published with a vLEI attestation (Publish &amp; Attest). Nothing is rebuilt: the frozen
     * manifest the wallet signed is published verbatim under the report label, with the same CIP-170
     * {@code ATTEST} record as a document under 170. Every retry re-sends the same bytes and the same
     * signature, so Retry Broadcast never needs a new wallet approval (decision D4).
     *
     * <p>Fails closed, before anything is submitted, unless the frozen bytes provably lead to the root
     * the wallet anchored ({@link #verifyAttestedBatch}).
     *
     * <p>Also builds a co-signer's copy of the report transaction (multi-signature, LOB-2461): the same
     * frozen bytes with that co-signer's own {@code ATTEST}, checked the same way against their AID.
     *
     * @param reportId the report this transaction publishes, for logs and problems only
     */
    public Either<ProblemDetail, API3BlockchainTransaction> pullAttestedBlockchainTransaction(
            String reportId, AttestedPublishBatch attestation) {
        Either<ProblemDetail, Map> frozen = verifyAttestedBatch(reportId, attestation);
        if (frozen.isLeft()) {
            return Either.left(frozen.getLeft());
        }

        return blockchainReaderPublicApi.getChainTip().flatMap(chainTip -> {
            long creationSlot = chainTip.getAbsoluteSlot();
            try {
                Map data = frozen.get();
                byte[] bytes = CborSerializationUtil.serialize(data);
                String json = MetadataToJsonNoSchemaConverter.cborBytesToJson(bytes);
                if (!jsonSchemaMetadataChecker.checkTransactionMetadata(json)) {
                    return Either.left(problem(INTERNAL_SERVER_ERROR, "INVALID_REPORT_METADATA",
                            "Attested report %s metadata is not valid according to the transaction schema."
                                    .formatted(reportId)));
                }

                Metadata metadata = MetadataBuilder.createMetadata();
                metadata.put(metadataLabel, new CBORMetadataMap(data));
                // The same CIP-170 ATTEST record a document carries (d = the payload SAID the wallet
                // anchored). With K = 1 the signed root is this tx's own 1447 digest, so nothing else is needed.
                metadata.put(CIP170_ATTEST_METADATA_TAG, cip170MetadataFactory.attestMap(
                        attestation.aid(), attestation.payloadSaid(), attestation.kelSequence()));

                byte[] serialisedTxBytes = serialiseTransaction(metadata);
                potentiallyStoreTxs(creationSlot, new SerializedCardanoL1Transaction(serialisedTxBytes, bytes, json));

                log.info("Built attested report tx for report {} (set {}, batch {}/{}, signer {})", reportId,
                        attestation.setId(), attestation.batchIndex() + 1, attestation.batchCount(), attestation.aid());

                return Either.right(new API3BlockchainTransaction(creationSlot, serialisedTxBytes, organiserAccount.baseAddress()));
            } catch (Exception e) {
                log.error("Error building the attested report tx for report {}", reportId, e);
                return Either.left(problem(INTERNAL_SERVER_ERROR, "ERROR_SERIALISING_METADATA",
                        "Error building attested report tx: %s".formatted(e.getMessage())));
            }
        });
    }

    /**
     * The publisher-side proof that it is about to publish exactly what the wallet signed:
     * <ol>
     *   <li>the frozen bytes are canonical (re-serialising them is a no-op), so the bytes on chain are the
     *       bytes that were hashed;</li>
     *   <li>leaf(frozen bytes) + Merkle path leads to the set root;</li>
     *   <li>the remotesign payload over that root saidifies to the SAID the wallet's KEL anchored, which is
     *       what {@code 170.d} carries.</li>
     * </ol>
     * A third party verifies the same three things from the transaction alone (plus the signer's KEL).
     *
     * @return the frozen manifest, deserialised, when every check passes
     */
    Either<ProblemDetail, Map> verifyAttestedBatch(String reportId, AttestedPublishBatch attestation) {
        if (attestation.batchCount() != 1) {
            // CIP-170 ATTEST carries one digest per tx: a batch of a multi-tx set has no on-chain way to show
            // its Merkle path yet (format spike, LOB-2456-SPIKE). Refuse rather than publish an unverifiable tx.
            return Either.left(attestationMismatch(reportId, "it is batch %d of %d, and only single-batch sets can be published"
                    .formatted(attestation.batchIndex() + 1, attestation.batchCount())));
        }
        if (!String.valueOf(metadataLabel).equals(attestation.metadataTag())) {
            return Either.left(attestationMismatch(reportId, "it was frozen for label %s, this publisher uses %d"
                    .formatted(attestation.metadataTag(), metadataLabel)));
        }
        try {
            byte[] frozenBytes = HexFormat.of().parseHex(attestation.metadataCborHex());
            DataItem item = CborSerializationUtil.deserialize(frozenBytes);
            if (!(item instanceof Map data)) {
                return Either.left(attestationMismatch(reportId, "the frozen manifest is not a CBOR map"));
            }
            if (!Arrays.equals(frozenBytes, CborSerializationUtil.serialize(data))) {
                return Either.left(attestationMismatch(reportId, "the frozen manifest is not canonical CBOR"));
            }

            String leaf = PublishingSetMerkle.leafDigest(frozenBytes);
            String computedRoot = PublishingSetMerkle.rootFromPath(leaf, attestation.batchIndex(),
                    attestation.batchCount(), attestation.merklePath());
            if (!computedRoot.equals(attestation.root())) {
                return Either.left(attestationMismatch(reportId, "its bytes lead to root %s, not the signed root %s"
                        .formatted(computedRoot, attestation.root())));
            }

            Object expectedSaid = remotesignRequestFactory.anchorRequestKed(attestation.aid(),
                    attestation.metadataTag(), attestation.root()).get("d");
            if (!attestation.payloadSaid().equals(expectedSaid)) {
                return Either.left(attestationMismatch(reportId, "the wallet anchored %s, but the root yields %s"
                        .formatted(attestation.payloadSaid(), expectedSaid)));
            }

            return Either.right(data);
        } catch (Exception e) {
            log.error("Could not verify the attested batch of report {}", reportId, e);
            return Either.left(attestationMismatch(reportId, e.getMessage()));
        }
    }

    private static ProblemDetail attestationMismatch(String reportId, String why) {
        log.error("Refusing to publish attested report {}: {}", reportId, why);
        return problem(CONFLICT, "ATTESTED_MANIFEST_MISMATCH",
                "Report %s is not covered by its vLEI attestation: %s.".formatted(reportId, why));
    }

    private static ProblemDetail problem(HttpStatus status, String title, String detail) {
        ProblemDetail problemDetail = ProblemDetail.forStatusAndDetail(status, detail);
        problemDetail.setTitle(title);
        return problemDetail;
    }

    private Either<ProblemDetail, API3BlockchainTransaction> handleTransactionCreation(MetadataMap metadataMap,
                                                                                 long creationSlot) {
        try {
            Map data = metadataMap.getMap();
            byte[] bytes = CborSerializationUtil.serialize(data);

            // we use json only for validation with json schema and for debugging (storing to a tmp file)
            String json = MetadataToJsonNoSchemaConverter.cborBytesToJson(bytes);

            Metadata metadata = MetadataBuilder.createMetadata();
            CBORMetadataMap cborMetadataMap = new CBORMetadataMap(data);

            metadata.put(metadataLabel, cborMetadataMap);
            if (keriEnabled) {
                metadata.put(
                        keriMetadataLabel,
                        keriService.orElseThrow(
                                () -> new IllegalStateException("KeriService not available"))
                                .interactWithIdentifier(cborMetadataMap)); // using the complete data for KERI
            }
            boolean isValid = jsonSchemaMetadataChecker.checkTransactionMetadata(json);

            if (!isValid) {
                ProblemDetail problemDetail = ProblemDetail.forStatusAndDetail(INTERNAL_SERVER_ERROR, "Metadata is not valid according to the transaction schema, we will not create a transaction!");
                problemDetail.setTitle("INVALID_REPORT_METADATA");
                return Either.left(problemDetail);
            }

            log.info("Metadata for tx validated, gonna serialise tx now...");

            byte[] serialisedTxBytes = serialiseTransaction(metadata);

            SerializedCardanoL1Transaction serializedTx = new SerializedCardanoL1Transaction(serialisedTxBytes, bytes, json);

            potentiallyStoreTxs(creationSlot, serializedTx);

            return Either.right(new API3BlockchainTransaction(creationSlot, serialisedTxBytes, organiserAccount.baseAddress()));
        } catch (Exception e) {
            log.error("Error serialising metadata to cbor", e);
            ProblemDetail problemDetail = ProblemDetail.forStatusAndDetail(INTERNAL_SERVER_ERROR, "Error serialising metadata to cbor: %s".formatted(e.getMessage()));
            problemDetail.setTitle("ERROR_SERIALISING_METADATA");
            return Either.left(problemDetail);
        }
    }

    // for debug and inspection only
    private void potentiallyStoreTxs(long creationSlot, SerializedCardanoL1Transaction tx) throws IOException {
        if (debugStoreOutputTx) {
            String timestamp = DateTimeFormatter.ISO_INSTANT.format(Instant.now());
            String name = "lob-txs-api3-metadata-%s-%s-%s".formatted(
                    runId,
                    timestamp,
                    creationSlot);
            Path tmpJsonTxFile = Files.createTempFile(name, ".json");
            Path tmpCborFile = Files.createTempFile(name, ".cbor");

            log.info("DebugStoreTx enabled, storing JSON tx metadata to file: {}", tmpJsonTxFile);
            Files.writeString(tmpJsonTxFile, tx.metadataJson());

            log.info("DebugStoreTx enabled, storing CBOR tx metadata to file: {}", tmpCborFile);
            Files.write(tmpCborFile, tx.metadataCbor());
        }
    }

    protected byte[] serialiseTransaction(Metadata metadata) throws CborSerializationException {
        QuickTxBuilder quickTxBuilder = new QuickTxBuilder(backendService);

        Tx tx = new Tx()
                .payToAddress(organiserAccount.baseAddress(), Amount.ada(2.0))
                .attachMetadata(metadata)
                .from(organiserAccount.baseAddress());

        return quickTxBuilder.compose(tx)
                .withSigner(SignerProviders.signerFrom(organiserAccount))
                .buildAndSign()
                .serialize();
    }

}
