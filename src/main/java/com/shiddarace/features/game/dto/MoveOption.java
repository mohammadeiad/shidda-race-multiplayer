package com.shiddarace.features.game.dto;

import com.shiddarace.features.game.model.Rank;
import com.shiddarace.features.game.model.Suit;

public record MoveOption(
        String actionType,
        String source,
        String cardId,
        String sequenceId,
        Integer slotIndex,
        Suit suit,
        Rank representedRank,
        String label
) {}
