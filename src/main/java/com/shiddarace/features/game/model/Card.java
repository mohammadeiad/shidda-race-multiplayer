package com.shiddarace.features.game.model;

public record Card(String id, Rank rank, Suit suit, int copy) {
    public boolean isWildcard() { return rank.isWildcard(); }
    public String label() {
        if (rank == Rank.JOKER) return "Joker";
        return rank.getDisplay() + (suit == null ? "" : suit.getSymbol());
    }
}
