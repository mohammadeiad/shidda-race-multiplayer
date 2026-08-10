package com.shiddarace.features.game.dto;

import com.shiddarace.features.game.model.Card;
import com.shiddarace.features.game.model.Rank;
import com.shiddarace.features.game.model.Suit;

public record CardView(String id, Rank rank, Suit suit, String label, boolean wildcard) {
    public static CardView from(Card card) {
        if (card == null) return null;
        return new CardView(card.id(), card.rank(), card.suit(), card.label(), card.isWildcard());
    }
}
