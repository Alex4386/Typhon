package me.alex4386.typhon.core.express;

/**
 * What heat or gas does to a block that stays where it is. The rules are in {@link AlterationTable};
 * a host applies them through {@code HostWorld.alter}.
 */
public enum Alteration {
    /** The rock reached the aureole grade (300 °C): loose ground hardens, plants on it die. */
    BAKE,
    /** The block touches molten rock: as {@link #BAKE}, stone becomes contact rock, and what burns is gone. */
    CONTACT,
    /** Acid gas over the ground: copper weathers one stage. */
    OXIDIZE;

    private static final Alteration[] VALUES = values();

    public static Alteration of(int ordinal) {
        return VALUES[ordinal];
    }
}
