package com.shiddarace.features.game.model;

public enum Rank {
    ACE("A"), TWO("2"), THREE("3"), FOUR("4"), FIVE("5"), SIX("6"), SEVEN("7"),
    EIGHT("8"), NINE("9"), TEN("10"), JACK("J"), QUEEN("Q"), KING("K"), JOKER("JOKER");

    private final String display;
    Rank(String display) { this.display = display; }
    public String getDisplay() { return display; }

    public boolean isWildcard() { return this == KING || this == JOKER; }
}
