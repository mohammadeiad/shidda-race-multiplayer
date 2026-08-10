package com.shiddarace.features.game;

import com.shiddarace.common.GameException;
import com.shiddarace.features.game.dto.*;
import org.junit.jupiter.api.Test;

import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class GameServiceConcurrencyTest {

    @Test
    void onlyOneOfTwoSimultaneousPlayersCanMutateTheSameTurnVersion() throws Exception {
        GameService service = new GameService();
        RoomSessionResponse host = service.createRoom(new CreateRoomRequest("Host", 2, 4));
        RoomSessionResponse guest = service.joinRoom(host.roomCode(), new JoinRoomRequest("Guest"));
        GameView hostView = service.startRoom(host.roomCode(), host.playerId(), host.playerToken());
        GameView guestView = service.getView(guest.roomCode(), guest.playerId(), guest.playerToken());

        assertTrue(hostView.yourTurn());
        assertFalse(guestView.yourTurn());
        long version = hostView.version();

        String hostCard = hostView.hand().get(0).id();
        String guestCard = guestView.hand().get(0).id();

        ActionRequest hostBurn = new ActionRequest("BURN_CARD", "HAND", hostCard, null, null, null, version);
        ActionRequest guestBurn = new ActionRequest("BURN_CARD", "HAND", guestCard, null, null, null, version);

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        AtomicInteger success = new AtomicInteger();
        AtomicInteger rejected = new AtomicInteger();

        ExecutorService pool = Executors.newFixedThreadPool(2);
        Future<?> one = pool.submit(() -> runAction(service, host, hostBurn, ready, go, success, rejected));
        Future<?> two = pool.submit(() -> runAction(service, guest, guestBurn, ready, go, success, rejected));

        assertTrue(ready.await(2, TimeUnit.SECONDS));
        go.countDown();
        one.get(3, TimeUnit.SECONDS);
        two.get(3, TimeUnit.SECONDS);
        pool.shutdownNow();

        assertEquals(1, success.get(), "Exactly one action should be accepted for a turn version");
        assertEquals(1, rejected.get(), "The competing action must be rejected");
    }

    private void runAction(GameService service, RoomSessionResponse player, ActionRequest request,
                           CountDownLatch ready, CountDownLatch go,
                           AtomicInteger success, AtomicInteger rejected) {
        ready.countDown();
        try {
            go.await();
            service.executeAction(player.roomCode(), player.playerId(), player.playerToken(), request);
            success.incrementAndGet();
        } catch (GameException ex) {
            assertTrue(ex.getCode().equals("NOT_YOUR_TURN") || ex.getCode().equals("STALE_STATE"));
            rejected.incrementAndGet();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            fail(ex);
        }
    }
}
