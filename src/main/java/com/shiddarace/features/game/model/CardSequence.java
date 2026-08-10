package com.shiddarace.features.game.model;

import java.util.ArrayList;
import java.util.List;

public class CardSequence {
    private final String id;
    private final int number;
    private final Suit suit;
    private final List<SequenceSlot> cards = new ArrayList<>();

    public CardSequence(String id, int number, Suit suit) {
        this.id = id;
        this.number = number;
        this.suit = suit;
    }

    public String getId() { return id; }
    public int getNumber() { return number; }
    public Suit getSuit() { return suit; }
    public List<SequenceSlot> getCards() { return cards; }
}
