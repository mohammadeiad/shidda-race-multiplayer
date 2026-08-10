package com.shiddarace.features.game.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record CreateRoomRequest(
        @NotBlank @Size(max = 22) String playerName,
        @Min(2) @Max(4) int maxPlayers,
        @Min(0) @Max(8) int jokerCount
) {}
