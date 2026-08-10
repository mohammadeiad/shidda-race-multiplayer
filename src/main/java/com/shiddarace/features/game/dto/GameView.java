package com.shiddarace.features.game.dto;

import com.shiddarace.features.game.model.RoomStatus;

import java.util.List;
import java.util.Map;

public record GameView(
        String roomCode,
        RoomStatus status,
        int maxPlayers,
        int jokerCount,
        long version,
        String viewerPlayerId,
        String currentPlayerId,
        String winnerPlayerId,
        boolean yourTurn,
        boolean canStart,
        int drawPileCount,
        int burnPileCount,
        CardView lastBurnedCard,
        String lastBurnedByPlayerId,
        List<PlayerView> players,
        List<SequenceView> sequences,
        List<CardView> hand,
        CardView exposedGround,
        boolean groundCleared,
        Map<String, List<MoveOption>> legalMoves
) {}
