package com.shiddarace.features.game;

import com.shiddarace.common.GameException;
import com.shiddarace.features.game.dto.*;
import com.shiddarace.features.game.model.*;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class GameServiceRulesTest {

    private static final List<Rank> LANE_RANKS = List.of(
            Rank.ACE, Rank.TWO, Rank.THREE, Rank.FOUR, Rank.FIVE, Rank.SIX,
            Rank.SEVEN, Rank.EIGHT, Rank.NINE, Rank.TEN, Rank.JACK, Rank.QUEEN
    );

    private final AtomicInteger cardIds = new AtomicInteger();

    @Test
    void finishingPlayerWinsImmediatelyAfterPlayingAllFiveHandCards() {
        Fixture f = fixture();
        Player actor = f.actor();
        actor.getGround().clear();
        actor.setGroundIndex(0);
        CardSequence lane = laneThrough(f.room(), Suit.HEARTS, Rank.SEVEN);
        setHand(actor, Suit.HEARTS, Rank.EIGHT, Rank.NINE, Rank.TEN, Rank.JACK, Rank.QUEEN);

        int deckBefore = f.room().getDeck().size();
        int turnBefore = f.room().getCurrentPlayerIndex();
        for (Card card : List.copyOf(actor.getHand())) {
            play(f, card, "HAND", "APPEND_TO_SEQUENCE", lane.getId(), null, Suit.HEARTS);
        }

        assertEquals(RoomStatus.FINISHED, f.room().getStatus());
        assertEquals(actor.getId(), f.room().getWinnerPlayerId());
        assertTrue(actor.getHand().isEmpty());
        assertEquals(deckBefore, f.room().getDeck().size(), "winning must not draw replacement cards");
        assertEquals(turnBefore, f.room().getCurrentPlayerIndex(), "winning must not advance the turn");
    }

    @Test
    void normalBurnStillRefillsWhileTableCardsRemain() {
        Fixture f = fixture();
        Player actor = f.actor();
        CardSequence lane = laneThrough(f.room(), Suit.CLUBS, Rank.SIX);
        setHand(actor, Suit.CLUBS, Rank.SEVEN, Rank.EIGHT, Rank.NINE, Rank.TEN, Rank.JACK);

        List<Card> openingHand = List.copyOf(actor.getHand());
        for (int i = 0; i < 4; i++) {
            play(f, openingHand.get(i), "HAND", "APPEND_TO_SEQUENCE", lane.getId(), null, Suit.CLUBS);
        }

        assertEquals(RoomStatus.STARTED, f.room().getStatus());
        assertNull(f.room().getWinnerPlayerId());
        assertEquals(1, actor.getHand().size());

        Card burned = actor.getHand().get(0);
        GameView afterBurn = f.service().executeAction(f.host().roomCode(), f.host().playerId(), f.host().playerToken(),
                new ActionRequest("BURN_CARD", "HAND", burned.id(), null, null, null, f.room().getVersion()));

        assertEquals(RoomStatus.STARTED, f.room().getStatus());
        assertNull(f.room().getWinnerPlayerId());
        assertEquals(5, actor.getHand().size());
        assertEquals(burned.id(), f.room().getLastBurnedCard().id());
        assertEquals(burned.id(), afterBurn.lastBurnedCard().id());
        assertEquals(actor.getId(), afterBurn.lastBurnedByPlayerId());
        assertEquals(f.guest().playerId(), f.room().currentPlayer().getId());
    }

    @Test
    void burningFinalHandCardAfterTableIsClearedWinsWithoutRefill() {
        Fixture f = fixture();
        Player actor = f.actor();
        actor.getGround().clear();
        actor.setGroundIndex(0);
        setHand(actor, Suit.SPADES, Rank.SEVEN);
        Card finalCard = actor.getHand().get(0);
        int deckBefore = f.room().getDeck().size();

        GameView finished = f.service().executeAction(f.host().roomCode(), f.host().playerId(), f.host().playerToken(),
                new ActionRequest("BURN_CARD", "HAND", finalCard.id(), null, null, null, f.room().getVersion()));

        assertEquals(RoomStatus.FINISHED, finished.status());
        assertTrue(actor.getHand().isEmpty());
        assertEquals(1, actor.getFinishPosition());
        assertEquals(f.host().playerId(), finished.winnerPlayerId());
        assertEquals(deckBefore, f.room().getDeck().size(), "a finished player must not receive five new cards");
    }

    @Test
    void exposedKingOrJokerCanBeTakenIntoHandAndRevealsNextTableCard() {
        for (Rank rank : List.of(Rank.KING, Rank.JOKER)) {
            Fixture f = fixture();
            Player actor = f.actor();
            Card wildcard = card(rank, rank == Rank.JOKER ? null : Suit.HEARTS);
            Card nextTableCard = card(Rank.FIVE, Suit.CLUBS);
            actor.getGround().clear();
            actor.getGround().add(wildcard);
            actor.getGround().add(nextTableCard);
            actor.setGroundIndex(0);
            int handBefore = actor.getHand().size();

            GameView result = f.service().executeAction(f.host().roomCode(), f.host().playerId(), f.host().playerToken(),
                    new ActionRequest("TAKE_GROUND_WILDCARD", "GROUND", wildcard.id(),
                            null, null, null, f.room().getVersion()));

            assertEquals(handBefore + 1, actor.getHand().size());
            assertTrue(actor.getHand().stream().anyMatch(card -> card.id().equals(wildcard.id())));
            assertEquals(nextTableCard.id(), actor.exposedGround().id());
            assertEquals(nextTableCard.id(), result.exposedGround().id());
            assertTrue(result.yourTurn(), "taking a table wildcard must not end the turn");
        }
    }

    @Test
    void normalExposedTableCardCannotBeTakenIntoHand() {
        Fixture f = fixture();
        Player actor = f.actor();
        Card normalCard = card(Rank.SEVEN, Suit.DIAMONDS);
        actor.getGround().clear();
        actor.getGround().add(normalCard);
        actor.setGroundIndex(0);
        int handBefore = actor.getHand().size();
        long versionBefore = f.room().getVersion();

        GameException error = assertThrows(GameException.class, () ->
                f.service().executeAction(f.host().roomCode(), f.host().playerId(), f.host().playerToken(),
                        new ActionRequest("TAKE_GROUND_WILDCARD", "GROUND", normalCard.id(),
                                null, null, null, versionBefore)));

        assertEquals("GROUND_CARD_NOT_WILDCARD", error.getCode());
        assertEquals(handBefore, actor.getHand().size());
        assertEquals(normalCard.id(), actor.exposedGround().id());
        assertEquals(versionBefore, f.room().getVersion());
    }

    @Test
    void clearingFinalGroundCardDoesNotWinWhileHandStillContainsCards() {
        Fixture f = fixture();
        Player actor = f.actor();
        CardSequence lane = laneThrough(f.room(), Suit.DIAMONDS, Rank.ACE);
        actor.getGround().clear();
        actor.setGroundIndex(0);
        Card finalGround = card(Rank.TWO, Suit.DIAMONDS);
        actor.getGround().add(finalGround);
        setHand(actor, Suit.SPADES, Rank.TWO, Rank.THREE, Rank.FOUR, Rank.FIVE, Rank.SIX);

        play(f, finalGround, "GROUND", "APPEND_TO_SEQUENCE", lane.getId(), null, Suit.DIAMONDS);

        assertTrue(actor.groundCleared());
        assertEquals(5, actor.getHand().size());
        assertEquals(RoomStatus.STARTED, f.room().getStatus());
        assertNull(f.room().getWinnerPlayerId());
    }

    @Test
    void gameplayActionAfterWinnerIsRejectedWithoutMutation() {
        Fixture f = fixture();
        Player actor = f.actor();
        Card card = actor.getHand().get(0);
        int handBefore = actor.getHand().size();
        long versionBefore = f.room().getVersion();
        f.room().setStatus(RoomStatus.FINISHED);
        f.room().setWinnerPlayerId(actor.getId());

        GameException error = assertThrows(GameException.class, () ->
                f.service().executeAction(f.host().roomCode(), f.host().playerId(), f.host().playerToken(),
                        new ActionRequest("BURN_CARD", "HAND", card.id(), null, null, null, versionBefore)));

        assertEquals("GAME_ALREADY_FINISHED", error.getCode());
        assertEquals(handBefore, actor.getHand().size());
        assertEquals(versionBefore, f.room().getVersion());
        assertEquals(actor.getId(), f.room().currentPlayer().getId());
    }

    @Test
    void firstPlaceIsAnnouncedAndRaceContinuesUntilEveryPlayerIsRanked() {
        GameService service = new GameService();
        RoomSessionResponse host = service.createRoom(new CreateRoomRequest("Host", 3, 4));
        RoomSessionResponse second = service.joinRoom(host.roomCode(), new JoinRoomRequest("Second"));
        RoomSessionResponse third = service.joinRoom(host.roomCode(), new JoinRoomRequest("Third"));
        service.startRoom(host.roomCode(), host.playerId(), host.playerToken());
        GameRoom room = room(service, host.roomCode());

        Player firstPlayer = room.findPlayer(host.playerId());
        firstPlayer.getGround().clear();
        firstPlayer.setGroundIndex(0);
        CardSequence lane = laneThrough(room, Suit.HEARTS, Rank.ACE);
        setHand(firstPlayer, Suit.HEARTS, Rank.TWO);
        service.executeAction(host.roomCode(), host.playerId(), host.playerToken(),
                new ActionRequest("APPEND_TO_SEQUENCE", "HAND", firstPlayer.getHand().get(0).id(),
                        lane.getId(), null, Suit.HEARTS, room.getVersion()));

        assertEquals(RoomStatus.STARTED, room.getStatus(), "other racers must be allowed to continue");
        assertEquals(1, firstPlayer.getFinishPosition());
        assertEquals(firstPlayer.getId(), room.getWinnerPlayerId());
        assertEquals(second.playerId(), room.currentPlayer().getId());

        Player secondPlayer = room.findPlayer(second.playerId());
        secondPlayer.getGround().clear();
        secondPlayer.setGroundIndex(0);
        setHand(secondPlayer, Suit.HEARTS, Rank.THREE);
        GameView finalView = service.executeAction(host.roomCode(), second.playerId(), second.playerToken(),
                new ActionRequest("APPEND_TO_SEQUENCE", "HAND", secondPlayer.getHand().get(0).id(),
                        lane.getId(), null, Suit.HEARTS, room.getVersion()));

        assertEquals(RoomStatus.FINISHED, room.getStatus());
        assertEquals(2, secondPlayer.getFinishPosition());
        assertEquals(3, room.findPlayer(third.playerId()).getFinishPosition());
        assertTrue(finalView.players().stream().allMatch(player -> player.finishPosition() != null));
    }

    @Test
    void roomCanHoldSixPlayers() {
        GameService service = new GameService();
        RoomSessionResponse host = service.createRoom(new CreateRoomRequest("Player 1", 6, 4));
        for (int number = 2; number <= 6; number++) {
            service.joinRoom(host.roomCode(), new JoinRoomRequest("Player " + number));
        }

        GameRoom room = room(service, host.roomCode());
        assertEquals(6, room.getPlayers().size());
        GameException full = assertThrows(GameException.class,
                () -> service.joinRoom(host.roomCode(), new JoinRoomRequest("Player 7")));
        assertEquals("ROOM_FULL", full.getCode());
    }

    @Test
    void soloTestRoomCanStartPlayRepeatedTurnsAndFinish() {
        GameService service = new GameService();
        RoomSessionResponse host = service.createRoom(new CreateRoomRequest("Solo", 1, 4));
        GameView started = service.startRoom(host.roomCode(), host.playerId(), host.playerToken());
        GameRoom room = room(service, host.roomCode());
        Player player = room.findPlayer(host.playerId());

        assertEquals(RoomStatus.STARTED, started.status());
        assertTrue(started.yourTurn());

        Card burned = player.getHand().get(0);
        GameView afterBurn = service.executeAction(host.roomCode(), host.playerId(), host.playerToken(),
                new ActionRequest("BURN_CARD", "HAND", burned.id(), null, null, null, room.getVersion()));

        assertEquals(RoomStatus.STARTED, afterBurn.status());
        assertTrue(afterBurn.yourTurn(), "a solo player must immediately receive the next turn");
        assertEquals(host.playerId(), afterBurn.currentPlayerId());

        player.getGround().clear();
        player.setGroundIndex(0);
        CardSequence lane = laneThrough(room, Suit.SPADES, Rank.ACE);
        setHand(player, Suit.SPADES, Rank.TWO);
        GameView finished = service.executeAction(host.roomCode(), host.playerId(), host.playerToken(),
                new ActionRequest("APPEND_TO_SEQUENCE", "HAND", player.getHand().get(0).id(),
                        lane.getId(), null, Suit.SPADES, room.getVersion()));

        assertEquals(RoomStatus.FINISHED, finished.status());
        assertEquals(1, player.getFinishPosition());
        assertEquals(host.playerId(), finished.winnerPlayerId());
        assertTrue(finished.canStart(), "the host can immediately run another solo test");
    }

    @Test
    void kingAndJokerCanEachStartEverySuitLane() {
        for (Rank wildcardRank : List.of(Rank.KING, Rank.JOKER)) {
            Fixture f = fixture();
            Player actor = f.actor();
            actor.getHand().clear();
            for (Suit suit : Suit.values()) {
                actor.getHand().add(card(wildcardRank, wildcardRank == Rank.JOKER ? null : Suit.HEARTS));
            }

            int index = 0;
            for (Suit suit : Suit.values()) {
                Card wildcard = actor.getHand().get(0);
                play(f, wildcard, "HAND", "START_SEQUENCE", null, null, suit);
                CardSequence created = f.room().getSequences().get(index++);
                assertEquals(suit, created.getSuit());
                assertEquals(Rank.ACE, created.getCards().get(0).getRepresentedRank());
                assertEquals(wildcardRank, created.getCards().get(0).getCard().rank());
            }
        }
    }

    @Test
    void kingAndJokerCanOptionallyCloseLaneAsQueen() {
        for (Rank wildcardRank : List.of(Rank.KING, Rank.JOKER)) {
            Fixture f = fixture();
            Player actor = f.actor();
            CardSequence lane = laneThrough(f.room(), Suit.CLUBS, Rank.JACK);
            Card wildcard = card(wildcardRank, wildcardRank == Rank.JOKER ? null : Suit.SPADES);
            actor.getHand().clear();
            actor.getHand().add(wildcard);

            play(f, wildcard, "HAND", "APPEND_TO_SEQUENCE", lane.getId(), null, Suit.CLUBS);

            assertFalse(f.room().getSequences().contains(lane), "a wildcard acting as Queen must close the lane");
            assertTrue(f.room().getDiscard().stream().anyMatch(card -> card.id().equals(wildcard.id())));
            assertEquals(RoomStatus.STARTED, f.room().getStatus(), "closing a lane does not force an unrelated win");
        }
    }

    @Test
    void realRepresentedCardReplacesWildcardAndWildcardReturnsToHand() {
        Fixture f = fixture();
        Player actor = f.actor();
        CardSequence lane = new CardSequence("replacement-lane", 1, Suit.HEARTS);
        lane.getCards().add(new SequenceSlot(card(Rank.ACE, Suit.HEARTS), Rank.ACE));
        lane.getCards().add(new SequenceSlot(card(Rank.TWO, Suit.HEARTS), Rank.TWO));
        Card joker = card(Rank.JOKER, null);
        lane.getCards().add(new SequenceSlot(joker, Rank.THREE));
        lane.getCards().add(new SequenceSlot(card(Rank.FOUR, Suit.HEARTS), Rank.FOUR));
        f.room().getSequences().clear();
        f.room().getSequences().add(lane);
        Card realThree = card(Rank.THREE, Suit.HEARTS);
        actor.getHand().clear();
        actor.getHand().add(realThree);
        actor.getHand().add(card(Rank.FIVE, Suit.CLUBS));

        play(f, realThree, "HAND", "REPLACE_WILDCARD", lane.getId(), 2, Suit.HEARTS);

        assertEquals(realThree.id(), lane.getCards().get(2).getCard().id());
        assertTrue(actor.getHand().stream().anyMatch(c -> c.id().equals(joker.id())));
        assertFalse(actor.getHand().stream().anyMatch(c -> c.id().equals(realThree.id())));
    }

    private Fixture fixture() {
        GameService service = new GameService();
        RoomSessionResponse host = service.createRoom(new CreateRoomRequest("Host", 2, 4));
        RoomSessionResponse guest = service.joinRoom(host.roomCode(), new JoinRoomRequest("Guest"));
        service.startRoom(host.roomCode(), host.playerId(), host.playerToken());
        GameRoom room = room(service, host.roomCode());
        return new Fixture(service, host, guest, room);
    }

    private void play(Fixture f, Card card, String source, String action, String sequenceId,
                      Integer slotIndex, Suit suit) {
        f.service().executeAction(f.host().roomCode(), f.host().playerId(), f.host().playerToken(),
                new ActionRequest(action, source, card.id(), sequenceId, slotIndex, suit, f.room().getVersion()));
    }

    private CardSequence laneThrough(GameRoom room, Suit suit, Rank lastRank) {
        CardSequence lane = new CardSequence("lane-" + cardIds.incrementAndGet(), 1, suit);
        for (Rank rank : LANE_RANKS) {
            lane.getCards().add(new SequenceSlot(card(rank, suit), rank));
            if (rank == lastRank) break;
        }
        room.getSequences().clear();
        room.getSequences().add(lane);
        return lane;
    }

    private void setHand(Player player, Suit suit, Rank... ranks) {
        player.getHand().clear();
        for (Rank rank : ranks) player.getHand().add(card(rank, suit));
    }

    private Card card(Rank rank, Suit suit) {
        return new Card("test-card-" + cardIds.incrementAndGet(), rank, suit, 1);
    }

    @SuppressWarnings("unchecked")
    private GameRoom room(GameService service, String roomCode) {
        try {
            Field field = GameService.class.getDeclaredField("rooms");
            field.setAccessible(true);
            return ((Map<String, GameRoom>) field.get(service)).get(roomCode);
        } catch (ReflectiveOperationException ex) {
            throw new AssertionError(ex);
        }
    }

    private record Fixture(GameService service, RoomSessionResponse host,
                           RoomSessionResponse guest, GameRoom room) {
        Player actor() { return room.findPlayer(host.playerId()); }
    }
}
