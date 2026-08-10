package com.shiddarace.features.game.model;

public class SequenceSlot {
    private Card card;
    private Rank representedRank;

    public SequenceSlot(Card card, Rank representedRank) {
        this.card = card;
        this.representedRank = representedRank;
    }

    public Card getCard() { return card; }
    public void setCard(Card card) { this.card = card; }
    public Rank getRepresentedRank() { return representedRank; }
    public void setRepresentedRank(Rank representedRank) { this.representedRank = representedRank; }
}
