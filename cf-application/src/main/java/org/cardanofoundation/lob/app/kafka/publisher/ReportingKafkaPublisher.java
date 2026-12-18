package org.cardanofoundation.lob.app.kafka.publisher;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import org.cardanofoundation.lob.app.reporting.dto.events.PublishReportEvent;
import org.cardanofoundation.lob.app.reporting.dto.events.RetryReportBroadcastEvent;

@Service
@RequiredArgsConstructor
@Slf4j
@ConditionalOnProperty(value = {"lob.reporting.enabled", "spring.kafka.enabled"}, havingValue = "true")
public class ReportingKafkaPublisher {

    private final KafkaTemplate<String, Object> kafkaTemplate;

    @Value("${lob.reporting.topics.publish-report-event}")
    private String publishReportEventTopic;

    @Value("${lob.reporting.topics.retry-report-broadcast-event}")
    private String retryReportBroadcastEventTopic;

    // After commit: a report must never reach the publisher while the transaction that published it can still roll back
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void handlePublishReportEvent(PublishReportEvent event) {
        log.info("Sending PublishReportEvent to Kafka: {}", event);
        kafkaTemplate.send(publishReportEventTopic, event);
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void handleRetryReportBroadcastEvent(RetryReportBroadcastEvent event) {
        log.info("Sending RetryReportBroadcastEvent to Kafka: {}", event);
        kafkaTemplate.send(retryReportBroadcastEventTopic, event);
    }

}
