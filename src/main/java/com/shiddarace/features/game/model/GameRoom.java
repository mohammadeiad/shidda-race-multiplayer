package com.shiddarace.features.game.model;

import java.util.*;
import java.util.concurrent.locks.ReentrantLock;

public class GameRoom {
    private final String code;
    private final int maxPlayers;
    private final int jokerCount;
    private final List<Player> players = new ArrayList<>();
    private final Deque<Card> deck = new ArrayDeque<>();
    private final List<Card> discard = new ArrayList<>();
    private final List<CardSequence> sequences = new ArrayList<>();
    private final Deque<String> log = new ArrayDeque<>();
    private final ReentrantLock actionLock = new ReentrantLock(true);

    private RoomStatus status = RoomStatus.WAITING;
    private int currentPlayerIndex;
    private long version = 1;
    private String winnerPlayerId;
    private Card lastBurnedCard;
    private String lastBurnedByPlayerId;

    public GameRoom(String code, int maxPlayers, int jokerCount) {
        this.code = code;
        this.maxPlayers = maxPlayers;
        this.jokerCount = jokerCount;
    }

    public String getCode() { return code; }
    public int getMaxPlayers() { return maxPlayers; }
    public int getJokerCount() { return jokerCount; }
    public List<Player> getPlayers() { return players; }
    public Deque<Card> getDeck() { return deck; }
    public List<Card> getDiscard() { return discard; }
    public List<CardSequence> getSequences() { return sequences; }
    public Deque<String> getLog() { return log; }
    public ReentrantLock getActionLock() { return actionLock; }
    public RoomStatus getStatus() { return status; }
    public void setStatus(RoomStatus status) { this.status = status; }
    public int getCurrentPlayerIndex() { return currentPlayerIndex; }
    public void setCurrentPlayerIndex(int currentPlayerIndex) { this.currentPlayerIndex = currentPlayerIndex; }
    public long getVersion() { return version; }
    public long incrementVersion() { return ++version; }
    public String getWinnerPlayerId() { return winnerPlayerId; }
    public void setWinnerPlayerId(String winnerPlayerId) { this.winnerPlayerId = winnerPlayerId; }
    public Card getLastBurnedCard() { return lastBurnedCard; }
    public void setLastBurnedCard(Card lastBurnedCard) { this.lastBurnedCard = lastBurnedCard; }
    public String getLastBurnedByPlayerId() { return lastBurnedByPlayerId; }
    public void setLastBurnedByPlayerId(String lastBurnedByPlayerId) { this.lastBurnedByPlayerId = lastBurnedByPlayerId; }
    public Player currentPlayer() { return players.isEmpty() ? null : players.get(currentPlayerIndex); }
    public Player findPlayer(String id) { return players.stream().filter(p -> p.getId().equals(id)).findFirst().orElse(null); }
}
