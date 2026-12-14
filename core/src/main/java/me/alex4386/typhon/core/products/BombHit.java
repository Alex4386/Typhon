package me.alex4386.typhon.core.products;

import java.util.UUID;

/**
 * Whole hits the event tier owed a target and fired (products plan P5). The host applies it on the
 * thread that owns the place or the player: core decided everything, the host only checks that the
 * target is still there (the roof is still the highest solid block of its column and still the
 * player's, the player still in the world).
 *
 * @param player the player hit; null for a roof
 * @param x,y,z the roof block, or the player's block when hit
 * @param hits clasts that hit since the last event
 * @param energyJ kinetic energy of the hardest of them
 * @param breaks whether the roof block breaks (the owed breaks reached one)
 * @param ignites whether a clast hot enough to light it hit what burns: the roof or the player
 * @param damageHp health points the player loses (0 for a roof)
 */
public record BombHit(UUID player, int x, int y, int z, int hits, double energyJ, boolean breaks, boolean ignites, double damageHp) {
    /** Where the host takes the hits from ({@link BombField#drainHits}). */
    @FunctionalInterface
    public interface Sink {
        void hit(BombHit hit);
    }
}
