package com.twilight.bots.companion.survival;

/**
 * Optional spatial targeting hint parsed from natural player chat
 * (e.g. "mine the tree by the water", "in front of me", "in front of you").
 */
public enum GatherHint {
    NONE,
    NEAR_WATER,
    IN_FRONT_OF_PLAYER,
    IN_FRONT_OF_BOT
}
