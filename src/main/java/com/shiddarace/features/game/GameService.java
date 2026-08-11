package com.shiddarace.features.game;

import com.shiddarace.common.GameException;
import com.shiddarace.features.game.dto.*;
import com.shiddarace.features.game.model.*;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class GameService {

    private static final List<Rank> SEQUENCE_RANKS = List.of(
            Rank.ACE, Rank.TWO, Rank.THREE, Rank.FOUR, Rank.FIVE, Rank.SIX,
            Rank.SEVEN, Rank.EIGHT, Rank.NINE, Rank.TEN, Rank.JACK, Rank.QUEEN
    );

    private static final char[] ROOM_CHARS = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789".toCharArray();
    private final SecureRandom secureRandom = new SecureRandom();
    private final Map<String, GameRoom> rooms = new ConcurrentHashMap<>();

    public RoomSessionResponse createRoom(CreateRoomRequest request) {
        String code = uniqueRoomCode();
        GameRoom room = new GameRoom(code, request.maxPlayers(), request.jokerCount());
        Player host = newPlayer(request.playerName(), true);
        room.getPlayers().add(host);
        addLog(room, host.getName() + " created the room.");
        rooms.put(code, room);
        return new RoomSessionResponse(code, host.getId(), host.getToken());
    }

    public RoomSessionResponse joinRoom(String rawCode, JoinRoomRequest request) {
        GameRoom room = requireRoom(rawCode);
        room.getActionLock().lock();
        try {
            if (room.getStatus() != RoomStatus.WAITING) {
                throw new GameException(HttpStatus.CONFLICT, "GAME_ALREADY_STARTED", "This game has already started.");
            }
            if (room.getPlayers().size() >= room.getMaxPlayers()) {
                throw new GameException(HttpStatus.CONFLICT, "ROOM_FULL", "This room is full.");
            }
            String requestedName = cleanName(request.playerName());
            boolean duplicate = room.getPlayers().stream().anyMatch(p -> p.getName().equalsIgnoreCase(requestedName));
            if (duplicate) {
                throw new GameException(HttpStatus.CONFLICT, "NAME_TAKEN", "That player name is already used in this room.");
            }
            Player player = newPlayer(requestedName, false);
            room.getPlayers().add(player);
            addLog(room, player.getName() + " joined the room.");
            room.incrementVersion();
            return new RoomSessionResponse(room.getCode(), player.getId(), player.getToken());
        } finally {
            room.getActionLock().unlock();
        }
    }

    public GameView startRoom(String rawCode, String playerId, String token) {
        GameRoom room = requireRoom(rawCode);
        room.getActionLock().lock();
        try {
            Player actor = authenticateUnsafe(room, playerId, token);
            if (!actor.isHost()) {
                throw new GameException(HttpStatus.FORBIDDEN, "HOST_ONLY", "Only the host can start the game.");
            }
            if (room.getStatus() != RoomStatus.WAITING && room.getStatus() != RoomStatus.FINISHED) {
                throw new GameException(HttpStatus.CONFLICT, "INVALID_ROOM_STATE", "The room cannot start a game right now.");
            }
            if (room.getPlayers().isEmpty()) {
                throw new GameException(HttpStatus.CONFLICT, "NOT_ENOUGH_PLAYERS", "At least 1 player is required.");
            }

            room.getDeck().clear();
            room.getDiscard().clear();
            room.getSequences().clear();
            room.setLastBurnedCard(null);
            room.setLastBurnedByPlayerId(null);
            for (Player p : room.getPlayers()) {
                p.getHand().clear();
                p.getGround().clear();
                p.setGroundIndex(0);
                p.setFinishPosition(null);
            }

            List<Card> cards = buildDeck(room.getJokerCount());
            Collections.shuffle(cards, secureRandom);
            room.getDeck().addAll(cards);

            for (int round = 0; round < 5; round++) {
                for (Player p : room.getPlayers()) {
                    Card card = drawOneUnsafe(room);
                    if (card != null) p.getHand().add(card);
                }
            }
            for (int round = 0; round < 5; round++) {
                for (Player p : room.getPlayers()) {
                    Card card = drawOneUnsafe(room);
                    if (card != null) p.getGround().add(card);
                }
            }

            room.setCurrentPlayerIndex(0);
            room.setStatus(RoomStatus.STARTED);
            room.setWinnerPlayerId(null);
            addLog(room, room.currentPlayer().getName() + " takes the first turn.");
            room.incrementVersion();
            return buildViewUnsafe(room, actor);
        } finally {
            room.getActionLock().unlock();
        }
    }

    public GameView executeAction(String rawCode, String playerId, String token, ActionRequest request) {
        GameRoom room = requireRoom(rawCode);
        room.getActionLock().lock();
        try {
            Player actor = authenticateUnsafe(room, playerId, token);

            if (room.getStatus() == RoomStatus.FINISHED) {
                throw new GameException(HttpStatus.CONFLICT, "GAME_ALREADY_FINISHED", "This game is already finished.");
            }
            if (room.getStatus() != RoomStatus.STARTED) {
                throw new GameException(HttpStatus.CONFLICT, "GAME_NOT_ACTIVE", "The game is not currently active.");
            }
            if (!Objects.equals(request.expectedVersion(), room.getVersion())) {
                throw new GameException(HttpStatus.CONFLICT, "STALE_STATE",
                        "The board changed before this move was processed. Use the latest game state.");
            }
            if (!room.currentPlayer().getId().equals(actor.getId())) {
                throw new GameException(HttpStatus.CONFLICT, "NOT_YOUR_TURN",
                        "It is currently " + room.currentPlayer().getName() + "'s turn.");
            }

            String type = request.actionType().trim().toUpperCase(Locale.ROOT);
            switch (type) {
                case "START_SEQUENCE", "APPEND_TO_SEQUENCE", "REPLACE_WILDCARD" ->
                        executePlayUnsafe(room, actor, request, type);
                case "TAKE_GROUND_WILDCARD" -> executeTakeGroundWildcardUnsafe(room, actor, request);
                case "BURN_CARD" -> executeBurnUnsafe(room, actor, request);
                case "REFILL_END_TURN" -> executeRefillEndTurnUnsafe(room, actor);
                default -> throw new GameException(HttpStatus.BAD_REQUEST, "UNKNOWN_ACTION", "Unknown action type: " + type);
            }

            room.incrementVersion();
            return buildViewUnsafe(room, actor);
        } finally {
            room.getActionLock().unlock();
        }
    }

    public GameView getView(String rawCode, String playerId, String token) {
        GameRoom room = requireRoom(rawCode);
        room.getActionLock().lock();
        try {
            Player viewer = authenticateUnsafe(room, playerId, token);
            return buildViewUnsafe(room, viewer);
        } finally {
            room.getActionLock().unlock();
        }
    }

    public boolean authenticate(String rawCode, String playerId, String token) {
        try {
            GameRoom room = requireRoom(rawCode);
            room.getActionLock().lock();
            try {
                authenticateUnsafe(room, playerId, token);
                return true;
            } finally {
                room.getActionLock().unlock();
            }
        } catch (GameException ex) {
            return false;
        }
    }

    public List<String> playerIds(String rawCode) {
        GameRoom room = requireRoom(rawCode);
        room.getActionLock().lock();
        try {
            return room.getPlayers().stream().map(Player::getId).toList();
        } finally {
            room.getActionLock().unlock();
        }
    }

    private void executePlayUnsafe(GameRoom room, Player actor, ActionRequest request, String type) {
        OwnedCard owned = requireOwnedCard(actor, request.source(), request.cardId());
        List<MoveOption> moves = legalMovesForCardUnsafe(room, actor, owned.card(), owned.source());

        MoveOption chosen = moves.stream()
                .filter(m -> m.actionType().equals(type))
                .filter(m -> Objects.equals(m.sequenceId(), request.sequenceId()))
                .filter(m -> Objects.equals(m.slotIndex(), request.slotIndex()))
                .filter(m -> request.suit() == null || m.suit() == request.suit())
                .findFirst()
                .orElseThrow(() -> new GameException(HttpStatus.CONFLICT, "ILLEGAL_MOVE", "That card cannot be played there."));

        removeOwnedCardUnsafe(actor, owned);

        if ("START_SEQUENCE".equals(type)) {
            int number = nextLaneNumber(room);
            CardSequence seq = new CardSequence(UUID.randomUUID().toString(), number, chosen.suit());
            seq.getCards().add(new SequenceSlot(owned.card(), Rank.ACE));
            room.getSequences().add(seq);
            if (owned.card().isWildcard()) {
                addLog(room, actor.getName() + " started Lane " + number + " with " + owned.card().label()
                        + " acting as A" + chosen.suit().getSymbol() + sourceSuffix(owned.source()));
            } else {
                addLog(room, actor.getName() + " started Lane " + number + " with " + owned.card().label() + sourceSuffix(owned.source()));
            }
        } else if ("APPEND_TO_SEQUENCE".equals(type)) {
            CardSequence seq = requireSequence(room, chosen.sequenceId());
            seq.getCards().add(new SequenceSlot(owned.card(), chosen.representedRank()));
            if (owned.card().isWildcard()) {
                addLog(room, actor.getName() + " played " + owned.card().label() + " as "
                        + chosen.representedRank().getDisplay() + seq.getSuit().getSymbol() + " on Lane " + seq.getNumber() + ".");
            } else {
                addLog(room, actor.getName() + " played " + owned.card().label() + " on Lane " + seq.getNumber() + sourceSuffix(owned.source()));
            }
            resolveCompletionUnsafe(room, seq);
        } else {
            CardSequence seq = requireSequence(room, chosen.sequenceId());
            SequenceSlot slot = seq.getCards().get(chosen.slotIndex());
            Card recovered = slot.getCard();
            slot.setCard(owned.card());
            slot.setRepresentedRank(chosen.representedRank());
            actor.getHand().add(recovered);
            addLog(room, actor.getName() + " replaced " + recovered.label() + " with " + owned.card().label()
                    + " on Lane " + seq.getNumber() + " and took the wildcard into hand.");
        }

        // A successful play can rank this player. Keep this check here so no
        // refill, burn, or draw can follow their finishing move.
        if (checkWinnerUnsafe(room, actor)) return;
    }

    private void executeBurnUnsafe(GameRoom room, Player actor, ActionRequest request) {
        if (request.cardId() == null || request.cardId().isBlank()) {
            throw new GameException(HttpStatus.BAD_REQUEST, "CARD_REQUIRED", "Choose a hand card to burn.");
        }
        int idx = indexOfCard(actor.getHand(), request.cardId());
        if (idx < 0) {
            throw new GameException(HttpStatus.CONFLICT, "CARD_NOT_IN_HAND", "That card is not in your hand.");
        }
        Card burned = actor.getHand().remove(idx);
        room.getDiscard().add(burned);
        room.setLastBurnedCard(burned);
        room.setLastBurnedByPlayerId(actor.getId());
        addLog(room, actor.getName() + " burned " + burned.label() + ".");
        if (checkWinnerUnsafe(room, actor)) return;
        drawToFiveUnsafe(room, actor);
        advanceTurnUnsafe(room);
    }

    private void executeTakeGroundWildcardUnsafe(GameRoom room, Player actor, ActionRequest request) {
        Card exposed = actor.exposedGround();
        if (exposed == null || request.cardId() == null || !exposed.id().equals(request.cardId())) {
            throw new GameException(HttpStatus.CONFLICT, "GROUND_CARD_NOT_EXPOSED",
                    "Only your currently exposed table card can be taken.");
        }
        if (!exposed.isWildcard()) {
            throw new GameException(HttpStatus.CONFLICT, "GROUND_CARD_NOT_WILDCARD",
                    "Only an exposed King or Joker can be taken into your hand.");
        }

        actor.setGroundIndex(actor.getGroundIndex() + 1);
        actor.getHand().add(exposed);
        addLog(room, actor.getName() + " took exposed " + exposed.label() + " from the table into hand.");
    }

    private void executeRefillEndTurnUnsafe(GameRoom room, Player actor) {
        if (!actor.getHand().isEmpty()) {
            throw new GameException(HttpStatus.CONFLICT, "HAND_NOT_EMPTY", "This action is only available when your hand is empty.");
        }
        if (actor.groundCleared()) {
            throw new GameException(HttpStatus.CONFLICT, "WIN_SHOULD_HAVE_RESOLVED", "Your ground is cleared and your hand is empty.");
        }
        drawToFiveUnsafe(room, actor);
        addLog(room, actor.getName() + " refilled an empty hand and ended the turn.");
        advanceTurnUnsafe(room);
    }

    private void advanceTurnUnsafe(GameRoom room) {
        int playerCount = room.getPlayers().size();
        for (int offset = 1; offset <= playerCount; offset++) {
            int candidate = (room.getCurrentPlayerIndex() + offset) % playerCount;
            if (!room.getPlayers().get(candidate).hasFinished()) {
                room.setCurrentPlayerIndex(candidate);
                addLog(room, "Turn passes to " + room.currentPlayer().getName() + ".");
                return;
            }
        }
    }

    private boolean checkWinnerUnsafe(GameRoom room, Player actor) {
        if (actor.groundCleared() && actor.getHand().isEmpty()) {
            int position = (int) room.getPlayers().stream().filter(Player::hasFinished).count() + 1;
            actor.setFinishPosition(position);
            if (position == 1) room.setWinnerPlayerId(actor.getId());
            addLog(room, actor.getName() + " finished in " + ordinal(position) + " place!");

            List<Player> stillRacing = room.getPlayers().stream().filter(p -> !p.hasFinished()).toList();
            if (stillRacing.size() == 1) {
                Player last = stillRacing.get(0);
                last.setFinishPosition(room.getPlayers().size());
                addLog(room, last.getName() + " takes " + ordinal(last.getFinishPosition()) + " place.");
                room.setStatus(RoomStatus.FINISHED);
            } else if (stillRacing.isEmpty()) {
                room.setStatus(RoomStatus.FINISHED);
            } else {
                advanceTurnUnsafe(room);
            }
            return true;
        }
        return false;
    }

    private List<MoveOption> legalMovesForCardUnsafe(GameRoom room, Player actor, Card card, String source) {
        List<MoveOption> moves = new ArrayList<>();
        if (card == null || room.getStatus() != RoomStatus.STARTED || room.currentPlayer() != actor) return moves;

        if (card.rank() == Rank.ACE) {
            moves.add(new MoveOption("START_SEQUENCE", source, card.id(), null, null, card.suit(), Rank.ACE,
                    "Start new " + card.suit().getSymbol() + " lane"));
        }
        if (card.isWildcard()) {
            for (Suit suit : Suit.values()) {
                moves.add(new MoveOption("START_SEQUENCE", source, card.id(), null, null, suit, Rank.ACE,
                        "Start new " + suit.getSymbol() + " lane with " + card.label() + " as A" + suit.getSymbol()));
            }
        }

        for (CardSequence seq : room.getSequences()) {
            Rank expected = nextRank(seq);
            if (expected != null) {
                if (card.isWildcard()) {
                    String label = expected == Rank.QUEEN
                            ? "Close Lane " + seq.getNumber() + " with " + card.label() + " as Q" + seq.getSuit().getSymbol()
                            : "Use " + card.label() + " as " + expected.getDisplay() + seq.getSuit().getSymbol() + " on Lane " + seq.getNumber();
                    moves.add(new MoveOption("APPEND_TO_SEQUENCE", source, card.id(), seq.getId(), null, seq.getSuit(), expected,
                            label));
                } else if (card.rank() != Rank.ACE && card.rank() != Rank.KING && card.suit() == seq.getSuit() && card.rank() == expected) {
                    moves.add(new MoveOption("APPEND_TO_SEQUENCE", source, card.id(), seq.getId(), null, seq.getSuit(), expected,
                            "Play " + card.label() + " on Lane " + seq.getNumber()));
                }
            }

            if (!card.isWildcard() && card.suit() == seq.getSuit()) {
                for (int i = 0; i < seq.getCards().size(); i++) {
                    SequenceSlot slot = seq.getCards().get(i);
                    if (slot.getCard().isWildcard() && slot.getRepresentedRank() == card.rank()) {
                        moves.add(new MoveOption("REPLACE_WILDCARD", source, card.id(), seq.getId(), i, seq.getSuit(), card.rank(),
                                "Replace " + slot.getCard().label() + " (" + card.label() + ") in Lane " + seq.getNumber()));
                    }
                }
            }
        }
        return moves;
    }

    private GameView buildViewUnsafe(GameRoom room, Player viewer) {
        List<PlayerView> playerViews = room.getPlayers().stream()
                .map(p -> new PlayerView(
                        p.getId(), p.getName(), p.isHost(), p.getHand().size(),
                        Math.max(0, p.getGround().size() - p.getGroundIndex()), CardView.from(p.exposedGround()),
                        p.getFinishPosition()
                )).toList();

        List<SequenceView> sequences = room.getSequences().stream()
                .sorted(Comparator.comparingInt(CardSequence::getNumber))
                .map(seq -> new SequenceView(
                        seq.getId(), seq.getNumber(), seq.getSuit(), nextRank(seq),
                        seq.getCards().stream()
                                .map(slot -> new SequenceSlotView(CardView.from(slot.getCard()), slot.getRepresentedRank()))
                                .toList()
                )).toList();

        boolean yourTurn = room.getStatus() == RoomStatus.STARTED && room.currentPlayer().getId().equals(viewer.getId());
        Map<String, List<MoveOption>> legal = new LinkedHashMap<>();
        if (yourTurn) {
            for (Card c : viewer.getHand()) {
                legal.put(c.id(), legalMovesForCardUnsafe(room, viewer, c, "HAND"));
            }
            Card ground = viewer.exposedGround();
            if (ground != null) legal.put(ground.id(), legalMovesForCardUnsafe(room, viewer, ground, "GROUND"));
        }

        String currentId = room.getStatus() == RoomStatus.STARTED ? room.currentPlayer().getId() : null;
        boolean canStart = (room.getStatus() == RoomStatus.WAITING || room.getStatus() == RoomStatus.FINISHED)
                && viewer.isHost() && !room.getPlayers().isEmpty();

        return new GameView(
                room.getCode(), room.getStatus(), room.getMaxPlayers(), room.getJokerCount(), room.getVersion(),
                viewer.getId(), currentId, room.getWinnerPlayerId(), yourTurn, canStart,
                room.getDeck().size(), room.getDiscard().size(), CardView.from(room.getLastBurnedCard()),
                room.getLastBurnedByPlayerId(), playerViews, sequences,
                viewer.getHand().stream().map(CardView::from).toList(), CardView.from(viewer.exposedGround()),
                viewer.groundCleared(), legal
        );
    }

    private Player authenticateUnsafe(GameRoom room, String playerId, String token) {
        if (playerId == null || token == null) {
            throw new GameException(HttpStatus.UNAUTHORIZED, "AUTH_REQUIRED", "Player credentials are required.");
        }
        Player player = room.findPlayer(playerId);
        if (player == null || !constantTimeEquals(player.getToken(), token)) {
            throw new GameException(HttpStatus.UNAUTHORIZED, "INVALID_PLAYER_TOKEN", "Invalid player session.");
        }
        return player;
    }

    private boolean constantTimeEquals(String a, String b) {
        if (a == null || b == null || a.length() != b.length()) return false;
        int result = 0;
        for (int i = 0; i < a.length(); i++) result |= a.charAt(i) ^ b.charAt(i);
        return result == 0;
    }

    private GameRoom requireRoom(String rawCode) {
        String code = rawCode == null ? "" : rawCode.trim().toUpperCase(Locale.ROOT);
        GameRoom room = rooms.get(code);
        if (room == null) throw new GameException(HttpStatus.NOT_FOUND, "ROOM_NOT_FOUND", "Room " + code + " was not found.");
        return room;
    }

    private CardSequence requireSequence(GameRoom room, String sequenceId) {
        return room.getSequences().stream().filter(s -> s.getId().equals(sequenceId)).findFirst()
                .orElseThrow(() -> new GameException(HttpStatus.CONFLICT, "SEQUENCE_NOT_FOUND", "That lane no longer exists."));
    }

    private OwnedCard requireOwnedCard(Player player, String sourceRaw, String cardId) {
        if (sourceRaw == null || cardId == null) {
            throw new GameException(HttpStatus.BAD_REQUEST, "CARD_REQUIRED", "Card source and card id are required.");
        }
        String source = sourceRaw.trim().toUpperCase(Locale.ROOT);
        if ("HAND".equals(source)) {
            int idx = indexOfCard(player.getHand(), cardId);
            if (idx < 0) throw new GameException(HttpStatus.CONFLICT, "CARD_NOT_IN_HAND", "That card is not in your hand.");
            return new OwnedCard(player.getHand().get(idx), source, idx);
        }
        if ("GROUND".equals(source)) {
            Card exposed = player.exposedGround();
            if (exposed == null || !exposed.id().equals(cardId)) {
                throw new GameException(HttpStatus.CONFLICT, "GROUND_CARD_NOT_EXPOSED", "Only your currently exposed ground card can be played.");
            }
            return new OwnedCard(exposed, source, player.getGroundIndex());
        }
        throw new GameException(HttpStatus.BAD_REQUEST, "INVALID_SOURCE", "Card source must be HAND or GROUND.");
    }

    private void removeOwnedCardUnsafe(Player player, OwnedCard owned) {
        if ("HAND".equals(owned.source())) {
            player.getHand().remove(owned.index());
        } else {
            player.setGroundIndex(player.getGroundIndex() + 1);
        }
    }

    private int indexOfCard(List<Card> cards, String cardId) {
        for (int i = 0; i < cards.size(); i++) if (cards.get(i).id().equals(cardId)) return i;
        return -1;
    }

    private Rank nextRank(CardSequence seq) {
        int index = seq.getCards().size();
        return index >= SEQUENCE_RANKS.size() ? null : SEQUENCE_RANKS.get(index);
    }

    private void resolveCompletionUnsafe(GameRoom room, CardSequence seq) {
        if (seq.getCards().size() < SEQUENCE_RANKS.size()) return;
        for (SequenceSlot slot : seq.getCards()) room.getDiscard().add(slot.getCard());
        room.getSequences().remove(seq);
        addLog(room, "Lane " + seq.getNumber() + " reached Queen and moved to the burn pile.");
    }

    private Card drawOneUnsafe(GameRoom room) {
        if (room.getDeck().isEmpty() && !room.getDiscard().isEmpty()) {
            List<Card> recycled = new ArrayList<>(room.getDiscard());
            room.getDiscard().clear();
            Collections.shuffle(recycled, secureRandom);
            room.getDeck().addAll(recycled);
            addLog(room, "The draw pile was empty, so the burn pile was shuffled into a new draw pile.");
        }
        return room.getDeck().pollLast();
    }

    private void drawToFiveUnsafe(GameRoom room, Player player) {
        while (player.getHand().size() < 5) {
            Card card = drawOneUnsafe(room);
            if (card == null) break;
            player.getHand().add(card);
        }
    }

    private List<Card> buildDeck(int jokerCount) {
        List<Card> cards = new ArrayList<>();
        List<Rank> normal = List.of(
                Rank.ACE, Rank.TWO, Rank.THREE, Rank.FOUR, Rank.FIVE, Rank.SIX,
                Rank.SEVEN, Rank.EIGHT, Rank.NINE, Rank.TEN, Rank.JACK, Rank.QUEEN, Rank.KING
        );
        for (int copy = 1; copy <= 2; copy++) {
            for (Suit suit : Suit.values()) {
                for (Rank rank : normal) {
                    cards.add(new Card(UUID.randomUUID().toString(), rank, suit, copy));
                }
            }
        }
        for (int i = 1; i <= jokerCount; i++) {
            cards.add(new Card(UUID.randomUUID().toString(), Rank.JOKER, null, i));
        }
        return cards;
    }

    private int nextLaneNumber(GameRoom room) {
        Set<Integer> used = new HashSet<>();
        room.getSequences().forEach(s -> used.add(s.getNumber()));
        int n = 1;
        while (used.contains(n)) n++;
        return n;
    }

    private Player newPlayer(String name, boolean host) {
        return new Player(UUID.randomUUID().toString(), UUID.randomUUID().toString().replace("-", ""), cleanName(name), host);
    }

    private String cleanName(String name) {
        String value = name == null ? "" : name.trim();
        return value.isBlank() ? "Player" : value;
    }

    private String uniqueRoomCode() {
        for (int attempt = 0; attempt < 1000; attempt++) {
            StringBuilder sb = new StringBuilder(6);
            for (int i = 0; i < 6; i++) sb.append(ROOM_CHARS[secureRandom.nextInt(ROOM_CHARS.length)]);
            String code = sb.toString();
            if (!rooms.containsKey(code)) return code;
        }
        throw new IllegalStateException("Could not allocate room code");
    }

    private void addLog(GameRoom room, String message) {
        room.getLog().addFirst(message);
        while (room.getLog().size() > 80) room.getLog().removeLast();
    }

    private String sourceSuffix(String source) {
        return "GROUND".equals(source) ? " from the ground." : ".";
    }

    private String ordinal(int number) {
        int mod100 = number % 100;
        if (mod100 >= 11 && mod100 <= 13) return number + "th";
        return switch (number % 10) {
            case 1 -> number + "st";
            case 2 -> number + "nd";
            case 3 -> number + "rd";
            default -> number + "th";
        };
    }

    private record OwnedCard(Card card, String source, int index) {}
}
