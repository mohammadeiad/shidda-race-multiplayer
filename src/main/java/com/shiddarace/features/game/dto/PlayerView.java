package com.shiddarace.features.game.dto;

public record PlayerView(
        String id,
        String name,
        boolean host,
        int handCount,
        int groundRemaining,
        CardView exposedGround,
        Integer finishPosition
) {}
