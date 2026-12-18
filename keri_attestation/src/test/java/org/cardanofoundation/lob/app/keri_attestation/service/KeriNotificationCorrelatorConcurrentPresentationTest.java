package org.cardanofoundation.lob.app.keri_attestation.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import id.veridian.signify.app.Exchanging;
import id.veridian.signify.app.Notifying;
import id.veridian.signify.app.clienting.SignifyClient;
import id.veridian.signify.generated.keria.model.ExchangeResource;
import id.veridian.signify.generated.keria.model.Exn;
import id.veridian.signify.generated.keria.model.Notification;
import id.veridian.signify.generated.keria.model.NotificationData;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import org.cardanofoundation.lob.app.keri_attestation.config.KeriAttestationClient;
import org.cardanofoundation.lob.app.keri_attestation.config.KeriAttestationProperties;
import org.cardanofoundation.lob.app.keri_attestation.service.KeriNotificationCorrelator.CorrelatedNotification;

/**
 * One Reeve agent serves every user, so two credential presentations can be waiting at the same time. Each
 * ceremony must claim only the offer or grant its own wallet sent: the exn's {@code i} is the sender (the wallet
 * that signed it), which {@link KeriCredentialService#sentBy} checks. Runs the real correlator against a mocked
 * KERIA notification queue holding both users' offers.
 */
@ExtendWith(MockitoExtension.class)
class KeriNotificationCorrelatorConcurrentPresentationTest {

    private static final List<String> OFFER_OR_GRANT_ROUTES = List.of(
            "/exn/ipex/offer", "/ipex/offer", "/exn/ipex/grant", "/ipex/grant");
    private static final String WALLET_A = "EWALLETA00000000000000000000000000000000000";
    private static final String WALLET_B = "EWALLETB00000000000000000000000000000000000";
    private static final String OFFER_A = "EOFFERA000000000000000000000000000000000000";
    private static final String OFFER_B = "EOFFERB000000000000000000000000000000000000";

    @Mock
    private SignifyClient client;
    @Mock
    private KeriAttestationClient keriClient;
    @Mock
    private Notifying.Notifications notifications;
    @Mock
    private Exchanging.Exchanges exchanges;

    private KeriNotificationCorrelator correlator;

    @BeforeEach
    void setUp() {
        lenient().when(keriClient.client()).thenReturn(client);
        lenient().when(client.notifications()).thenReturn(notifications);
        lenient().when(client.exchanges()).thenReturn(exchanges);
        correlator = new KeriNotificationCorrelator(keriClient, new KeriAttestationProperties(
                true, null, "identifier", null, null,
                Duration.parse("PT1H"), Duration.parse("PT24H"), Duration.parse("PT3M"), Duration.ofMillis(5),
                3, new KeriAttestationProperties.Limits(3, Duration.parse("PT10S")),
                Duration.parse("PT15S"), Duration.parse("PT30M"), Duration.parse("PT2S"), Duration.parse("PT3S"),
                Duration.parse("PT2M"), null));

        // User A's wallet answered first; user B's offer is behind it in the agent's queue.
        when(notifications.list(anyInt(), anyInt())).thenReturn(new Notifying.Notifications.NotificationListResponse(
                0, 2, 2, List.of(offerNote("note-a", OFFER_A), offerNote("note-b", OFFER_B))));
        lenient().when(exchanges.get(OFFER_A)).thenReturn(offer(OFFER_A, WALLET_A));
        lenient().when(exchanges.get(OFFER_B)).thenReturn(offer(OFFER_B, WALLET_B));
    }

    private static Notification offerNote(String id, String exnSaid) {
        return new Notification().i(id).dt("2026-12-17T00:00:00.000000+00:00").r(false)
                .a(new NotificationData().r("/exn/ipex/offer").d(exnSaid).m(""));
    }

    private static Optional<ExchangeResource> offer(String said, String wallet) {
        return Optional.of(new ExchangeResource().exn(new Exn()
                .d(said).i(wallet).r("/ipex/offer").a(Map.of()).e(Map.of())));
    }

    @Test
    void routeOnly_userBsCeremonyClaimsUserAsOffer() {
        // The behaviour before the fix: the first unread offer wins, whoever sent it.
        Optional<CorrelatedNotification> claimed = correlator.awaitByRoute(OFFER_OR_GRANT_ROUTES, Duration.ofMillis(200));

        assertTrue(claimed.isPresent());
        assertEquals(WALLET_A, claimed.get().exn().get("i"), "user B's ceremony took user A's offer");
    }

    @Test
    void sentBy_userBsCeremonyClaimsOnlyItsOwnWalletsOffer_andLeavesUserAsUntouched() {
        Optional<CorrelatedNotification> claimed = correlator.awaitByRoute(OFFER_OR_GRANT_ROUTES,
                Duration.ofMillis(200), Set.of(), KeriCredentialService.sentBy(WALLET_B));

        assertTrue(claimed.isPresent());
        assertEquals("note-b", claimed.get().notificationId());
        assertEquals(WALLET_B, claimed.get().exn().get("i"));
        // User A's offer stays unread for user A's own ceremony.
        verify(notifications, never()).mark("note-a");
        verify(notifications, never()).delete("note-a");
    }

    @Test
    void sentBy_aWalletWithNothingQueued_timesOutInsteadOfTakingAnotherUsersReply() {
        Optional<CorrelatedNotification> claimed = correlator.awaitByRoute(OFFER_OR_GRANT_ROUTES,
                Duration.ofMillis(50), Set.of(), KeriCredentialService.sentBy("EWALLETC00000000000000000000000000000000000"));

        assertTrue(claimed.isEmpty());
        verify(notifications, never()).mark(anyString());
    }
}
