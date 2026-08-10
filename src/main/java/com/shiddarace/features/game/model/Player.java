package com.shiddarace.features.game.model;

import java.util.ArrayList;
import java.util.List;

public class Player {
    private final String id;
    private final String token;
    private final String name;
    private final boolean host;
    private final List<Card> hand = new ArrayList<>();
    private final List<Card> ground = new ArrayList<>();
    private int groundIndex;

    public Player(String id, String token, String name, boolean host) {
        this.id = id;
        this.token = token;
        this.name = name;
        this.host = host;
    }

    public String getId() { return id; }
    public String getToken() { return token; }
    public String getName() { return name; }
    public boolean isHost() { return host; }
    public List<Card> getHand() { return hand; }
    public List<Card> getGround() { return ground; }
    public int getGroundIndex() { return groundIndex; }
    public void setGroundIndex(int groundIndex) { this.groundIndex = groundIndex; }
    public Card exposedGround() { return groundIndex < ground.size() ? ground.get(groundIndex) : null; }
    public boolean groundCleared() { return groundIndex >= ground.size(); }
}
