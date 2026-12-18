package org.cardanofoundation.lob.app.blockchain_publisher.service.publish;

import static org.cardanofoundation.lob.app.blockchain_publisher.domain.core.BlockchainPublishStatus.SUBMITTED;
import static org.springframework.http.HttpStatus.INTERNAL_SERVER_ERROR;

import java.util.HashSet;
import java.util.Optional;
import java.util.Set;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.bloxbean.cardano.client.api.exception.ApiException;
import com.bloxbean.cardano.client.transaction.util.TransactionUtil;
import io.vavr.control.Either;

import org.cardanofoundation.lob.app.blockchain_common.BlockchainException;
import org.cardanofoundation.lob.app.blockchain_publisher.domain.core.L1Batch;
import org.cardanofoundation.lob.app.blockchain_publisher.domain.core.L1Submission;
import org.cardanofoundation.lob.app.blockchain_publisher.domain.entity.txs.L1SubmissionData;
import org.cardanofoundation.lob.app.blockchain_publisher.domain.publish.PublishableEntity;
import org.cardanofoundation.lob.app.blockchain_publisher.service.transation_submit.TransactionSubmissionService;
import org.cardanofoundation.lob.app.blockchain_reader.BlockchainReaderPublicApiIF;
import org.cardanofoundation.lob.app.organisation.OrganisationPublicApi;
import org.cardanofoundation.lob.app.organisation.domain.entity.Organisation;

/**
 * Generic dispatcher that publishes any {@link CardanoPublishable} type to Cardano L1. Replaces the previously
 * duplicated {@code BlockchainTransactionsDispatcher} and {@code BlockchainReportsDispatcher}: the whole
 * fetch -> lock -> build -> submit -> update -> notify pipeline lives here once, and per-type behaviour is
 * supplied entirely by the injected module.
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class CardanoDispatcher {

    private final OrganisationPublicApi organisationPublicApi;
    private final TransactionSubmissionService transactionSubmissionService;
    private final L1SubmissionDataUpdater l1SubmissionDataUpdater;
    private final BlockchainReaderPublicApiIF blockchainReaderPublicApi;

    @Value("${lob.blockchain_publisher.dispatcher.pullBatchSize:50}")
    private int pullBatchSize = 50;

    @Transactional
    public <E extends PublishableEntity> void dispatch(CardanoPublishable<E> module) {
        log.debug("Dispatching '{}' to the cardano blockchain...", module.type());

        for (Organisation organisation : organisationPublicApi.listAll()) {
            String organisationId = organisation.getId();

            Set<E> ready = module.findReadyToDispatch(organisationId, pullBatchSize);
            Set<E> toDispatch = module.dispatchingStrategy().apply(organisationId, ready);

            if (module.supportsLocking()) {
                Set<E> toUnlock = new HashSet<>(ready);
                toUnlock.removeAll(toDispatch);
                module.unlock(toUnlock);
            }

            if (toDispatch.isEmpty()) {
                log.debug("No pending '{}' to dispatch for organisationId:{}", module.type(), organisationId);
                continue;
            }

            log.info("Dispatching '{}' for organisationId:{}, count:{}", module.type(), organisationId, toDispatch.size());
            for (Set<E> unit : module.groupForDispatch(toDispatch)) {
                if (!unit.isEmpty()) {
                    dispatchUnit(module, organisationId, unit);
                }
            }
        }
    }

    private <E extends PublishableEntity> void dispatchUnit(CardanoPublishable<E> module,
                                                            String organisationId,
                                                            Set<E> unit) {
        if (module.supportsLocking()) {
            module.lock(unit);
        }

        try {
            Set<E> toSend = module.tracksSubmittedTransactions() ? notYetOnChain(module, organisationId, unit) : unit;
            if (toSend.isEmpty()) {
                return;
            }

            Either<ProblemDetail, Optional<L1Batch<E>>> builtE = module.buildL1Transaction(organisationId, toSend);

            if (builtE.isLeft() || builtE.get().isEmpty()) {
                String reason = builtE.isLeft() ? builtE.getLeft().getDetail() : "Empty response";
                log.warn("Could not build L1 transaction for '{}', organisationId:{}, reason:{}", module.type(), organisationId, reason);
                applyFailure(module, organisationId, unit, reason);
                return;
            }

            L1Batch<E> batch = builtE.get().orElseThrow();
            if (module.tracksSubmittedTransactions()) {
                submitTracked(module, organisationId, batch);
            } else {
                submitAndUpdate(module, organisationId, batch);
            }
        } catch (ApiException | BlockchainException e) {
            log.error("Error sending '{}' on chain and / or updating db", module.type(), e);
            applyFailure(module, organisationId, unit, e.getMessage());
        } catch (Exception e) {
            log.error("Unexpected error while sending '{}' on chain and / or updating db", module.type(), e);
            ProblemDetail problemDetail = ProblemDetail.forStatusAndDetail(INTERNAL_SERVER_ERROR, e.getMessage());
            applyFailure(module, organisationId, unit, problemDetail.getDetail());
        } finally {
            if (module.supportsLocking()) {
                module.unlock(unit);
            }
        }
    }

    private <E extends PublishableEntity> void submitAndUpdate(CardanoPublishable<E> module,
                                                               String organisationId,
                                                               L1Batch<E> batch) throws ApiException {
        L1Submission l1Submission = transactionSubmissionService.submitTransactionWithPossibleConfirmation(batch.serialisedTxData(), batch.receiverAddress());

        String txHash = l1Submission.txHash();
        Optional<Long> absoluteSlot = l1Submission.absoluteSlot();

        for (E entity : batch.submitted()) {
            entity.setL1SubmissionData(Optional.of(L1SubmissionData.builder()
                    .transactionHash(txHash)
                    .absoluteSlot(absoluteSlot.orElse(null)) // if tx is not confirmed yet, slot will not be available
                    .creationSlot(batch.creationSlot())
                    .publishStatus(SUBMITTED)
                    .build()));
            module.store(entity);
        }

        module.notifyLedgerUpdate(organisationId, batch.submitted());

        log.info("'{}' submitted to blockchain, l1Submission:{}", module.type(), l1Submission);
    }

    /**
     * LOB-2526: the hash is stored as soon as the node accepts the transaction. Waiting for the confirmation is
     * best effort: if it fails (node restarting, timeout), the entity stays SUBMITTED with its hash and the watchdog
     * confirms or rolls it back, instead of the send being counted as failed and the hash lost.
     */
    private <E extends PublishableEntity> void submitTracked(CardanoPublishable<E> module,
                                                             String organisationId,
                                                             L1Batch<E> batch) {
        String txHash;
        try {
            txHash = transactionSubmissionService.submitTransaction(batch.serialisedTxData());
        } catch (Exception e) {
            // "already included" / "inputs spent": the node may be rejecting this exact transaction because it landed
            String builtTxHash = txHashOf(batch.serialisedTxData());
            if (builtTxHash != null && isOnChain(builtTxHash)) {
                log.warn("'{}' tx {} was rejected but is already on-chain, keeping it as submitted", module.type(), builtTxHash);
                markSubmitted(module, organisationId, batch.submitted(), builtTxHash, batch.creationSlot(), Optional.empty());
                return;
            }
            throw e;
        }

        markSubmitted(module, organisationId, batch.submitted(), txHash, batch.creationSlot(), Optional.empty());

        try {
            L1Submission confirmation = transactionSubmissionService.awaitConfirmation(txHash, batch.receiverAddress());
            if (confirmation.absoluteSlot().isPresent()) {
                markSubmitted(module, organisationId, batch.submitted(), txHash, batch.creationSlot(), confirmation.absoluteSlot());
            }
        } catch (Exception e) {
            log.warn("'{}' tx {} was accepted by the node, but waiting for its confirmation failed: {}. The watchdog will follow it up.",
                    module.type(), txHash, e.getMessage());
        }
    }

    /**
     * LOB-2526: a row that already carries a hash (e.g. reset for another try) is only sent again if that
     * transaction isn't on-chain, so a landed transaction is never published twice. Rows found on-chain are marked
     * SUBMITTED (the watchdog finalises them); the rest are returned to be sent.
     */
    private <E extends PublishableEntity> Set<E> notYetOnChain(CardanoPublishable<E> module,
                                                               String organisationId,
                                                               Set<E> unit) {
        Set<E> onChain = new HashSet<>();
        Set<E> unknown = new HashSet<>();
        for (E entity : unit) {
            Optional<L1SubmissionData> previous = entity.getL1SubmissionData();
            Optional<String> previousHash = previous.flatMap(L1SubmissionData::getTransactionHash);
            ChainCheck check = previousHash.map(this::lookUpOnChain).orElse(ChainCheck.NOT_ON_CHAIN);
            switch (check) {
                case ON_CHAIN -> {
                    entity.setL1SubmissionData(Optional.of(L1SubmissionData.builder()
                            .transactionHash(previousHash.orElseThrow())
                            .creationSlot(previous.flatMap(L1SubmissionData::getCreationSlot).orElse(null))
                            .absoluteSlot(previous.flatMap(L1SubmissionData::getAbsoluteSlot).orElse(null))
                            .publishStatus(SUBMITTED)
                            .build()));
                    module.store(entity);
                    onChain.add(entity);
                    log.info("'{}' previous tx {} is already on-chain, not sending it again", module.type(),
                            previousHash.orElseThrow());
                }
                case UNKNOWN -> {
                    // Fail closed: the chain can't tell us whether the earlier tx landed, so sending a new one
                    // could publish the same signed data twice. Try again on the next run.
                    log.warn("'{}' could not check whether previous tx {} is on-chain; not sending it again this run",
                            module.type(), previousHash.orElseThrow());
                    unknown.add(entity);
                }
                case NOT_ON_CHAIN -> {
                    // no hash yet, or the earlier tx never landed: send it
                }
            }
        }
        if (!onChain.isEmpty()) {
            module.notifyLedgerUpdate(organisationId, onChain);
        }

        Set<E> remaining = new HashSet<>(unit);
        remaining.removeAll(onChain);
        remaining.removeAll(unknown);

        return remaining;
    }

    private static String txHashOf(byte[] serialisedTx) {
        try {
            return TransactionUtil.getTxHash(serialisedTx);
        } catch (Exception e) {
            return null;
        }
    }

    private boolean isOnChain(String txHash) {
        return lookUpOnChain(txHash) == ChainCheck.ON_CHAIN;
    }

    /** What the chain says about a transaction we sent before. */
    private enum ChainCheck {
        ON_CHAIN,
        NOT_ON_CHAIN,
        /** The chain couldn't be asked (reader error or exception). */
        UNKNOWN
    }

    private ChainCheck lookUpOnChain(String txHash) {
        try {
            return blockchainReaderPublicApi.getTxDetails(txHash)
                    .fold(problem -> {
                        log.warn("Could not check whether tx {} is on-chain: {}", txHash, problem.getDetail());
                        return ChainCheck.UNKNOWN;
                    }, details -> details.isPresent() ? ChainCheck.ON_CHAIN : ChainCheck.NOT_ON_CHAIN);
        } catch (Exception e) {
            log.warn("Could not check whether tx {} is on-chain: {}", txHash, e.getMessage());
            return ChainCheck.UNKNOWN;
        }
    }

    private <E extends PublishableEntity> void markSubmitted(CardanoPublishable<E> module, String organisationId,
                                                             Set<E> entities, String txHash, long creationSlot,
                                                             Optional<Long> absoluteSlot) {
        for (E entity : entities) {
            entity.setL1SubmissionData(Optional.of(L1SubmissionData.builder()
                    .transactionHash(txHash)
                    .absoluteSlot(absoluteSlot.orElse(null))
                    .creationSlot(creationSlot)
                    .publishStatus(SUBMITTED)
                    .build()));
            module.store(entity);
        }
        module.notifyLedgerUpdate(organisationId, entities);
        log.info("'{}' submitted to blockchain, txHash:{}, confirmed slot:{}", module.type(), txHash, absoluteSlot.orElse(null));
    }

    private <E extends PublishableEntity> void applyFailure(CardanoPublishable<E> module,
                                                            String organisationId,
                                                            Set<E> unit,
                                                            String reason) {
        for (E entity : unit) {
            entity.setL1SubmissionData(Optional.of(l1SubmissionDataUpdater.applyFailure(entity.getL1SubmissionData(), reason)));
            module.store(entity);
        }
        module.notifyLedgerUpdate(organisationId, unit);
    }

}
