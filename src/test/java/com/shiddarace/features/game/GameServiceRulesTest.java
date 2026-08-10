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
    void fourSuccessfulFinishingPlaysDoNotWinAndNormalBurnStillRefills() {
        Fixture f = fixture();
        Player actor = f.actor();
        actor.getGround().clear();
        actor.setGroundIndex(0);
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
