package com.shiddarace.features.game.dto;

import com.shiddarace.features.game.model.Suit;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

public record ActionRequest(
        @NotBlank String actionType,
        String source,
        String cardId,
        String sequenceId,
        Integer slotIndex,
        Suit suit,
        @NotNull Long expectedVersion
) {}
