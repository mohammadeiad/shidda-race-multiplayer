package com.shiddarace.features.game.dto;

import com.shiddarace.features.game.model.Rank;
import com.shiddarace.features.game.model.Suit;

import java.util.List;

public record SequenceView(
        String id,
        int number,
        Suit suit,
        Rank nextRank,
        List<SequenceSlotView> cards
) {}
