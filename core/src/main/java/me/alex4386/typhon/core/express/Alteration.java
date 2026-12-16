package me.alex4386.typhon.core.express;

/**
 * What heat or gas does to a block that stays where it is. The rules are in {@link AlterationTable};
 * a host applies them through {@code HostWorld.alter}.
 */
public enum Alteration {
    /** The rock reached the aureole grade (300 °C): loose ground hardens, plants on it die. */
    BAKE,
    /**
     * The block touches molten rock: as {@link #BAKE}, and what burns is gone. The heat does not get
     * through the whole block to the aureole grade, so rock stays what it is ({@link AlterationTable#contact}).
     */
    CONTACT,
    /** Acid gas over the ground: copper weathers one stage. */
    OXIDIZE,
    /** Soil too hot for roots (60 °C): grass, moss and farmland become bare dirt. */
    SCORCH,
    /** Heat or acid gas that small plants do not survive: they go; trees and what people built of wood stay. */
    KILL_PLANT,
    /** As {@link #KILL_PLANT}, and a tree standing there dies: its leaves go, its wood stays. */
    KILL_TREE,
    /** Hot enough to light wood (300 °C): the tree goes as a whole. */
    BURN_TREE,
    /** Ground above freezing: the snow layer, snow block or ice there melts. */
    MELT_SNOW,
    /** Water standing on ground above its boiling point: the block boils away. */
    EVAPORATE,
    /** As {@link #CONTACT}, and the heat gets through the whole block to the aureole grade: fine-grained rock becomes hornfels. */
    CONTACT_AUREOLE,
    /** As {@link #CONTACT_AUREOLE}, hot enough through the block to recrystallise quartz: sandstone becomes quartzite. */
    CONTACT_INNER,
    /** Acid gas turned most of the rock to clay: rock becomes argillic rock (AlterationTable#product). */
    ARGILLIZE,
    /**
     * The load on a player's roof passed what it carries (products plan P7): the block a player placed there
     * breaks. Only a block a player placed: the host leaves anything else.
     */
    COLLAPSE,
    /** Tephra on a crop past what it survives (products plan P7): the crop plant goes; its farmland stays. Nothing else. */
    CROP_LOSS,
    /**
     * A density current passed (products plan P13b): the host measures the upright tree whose trunk the block is of and
     * asks {@code products.pdc.TreeFall} with the passage published there. A felled tree's trunk lies along the flow on
     * its downstream side and its leaves go. Nothing else.
     */
    TOPPLE,
    /** A deposit at least {@code TreeFall.CHARRING_C} hot buried the block (products plan P13b): a log or plank block chars through. Nothing else. */
    CHAR,
    /**
     * A density current broke the block (products plan P13): glass, a wooden door or masonry on a face toward the flow, past
     * what it carries ({@code products.pdc.Walls}). Only a block a player placed: the host leaves anything else. The core
     * books its glass or rubble into the deposit of its column.
     */
    WRECK;

    private static final Alteration[] VALUES = values();

    public static Alteration of(int ordinal) {
        return VALUES[ordinal];
    }
}
