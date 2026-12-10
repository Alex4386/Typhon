package me.alex4386.typhon.core.platform;

/**
 * What the simulation tells blocks apart by. Each host maps these to its own blocks, both ways.
 * Expected to grow with the lava, bomb and ash rebuilds (layered ash, glowing crust stages, ice and snow).
 */
public enum BlockKind {
    AIR, WATER, LAVA,
    /** Hot crust over molten lava. */
    MOLTEN_CRUST,
    BASALT, ANDESITE, RHYOLITE, SCORIA, ASH, OBSIDIAN,
    /** Any other solid ground; read only, a host never has to place it. */
    ROCK,
    /** Burns or is buried: plants, wood, leaves. Read only. */
    VEGETATION,
    /** Anything else the simulation does not care about. Read only. */
    OTHER
}
