package com.lunarboreal.api.service;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextColor;

import java.util.UUID;

/** The public badge from a player's approved creator profile. */
public interface CreatorBadgeService {
    TextColor COLOR = TextColor.color(0xB084FF);

    /** Safe to call off the server thread. Returns an empty component for unverified players. */
    Component badge(UUID playerId, boolean interactive);
}
