package me.alex4386.typhon.core.plumbing;

/** What a host has to know of that happened in a volcano's plumbing; drained with {@link Plumbing#drainEvents}. */
public sealed interface PlumbingEvent {
    /** A dike reached the surface away from the main vent: a vent record of that name was added to the volcano. */
    record FlankBreakout(int x, int y, int z, double strikeRad, int lengthBlocks, String ventName) implements PlumbingEvent {}

    record EruptionStarted(String vent) implements PlumbingEvent {}

    record EruptionEnded(String vent) implements PlumbingEvent {}

    /** The roof of a drained reservoir foundered: the caldera hook. */
    record RoofCollapse(int reservoirId, double volumeM3) implements PlumbingEvent {}

    record Quake(SeismicEvent event) implements PlumbingEvent {}

    /** A sprint ended: it ran its years, or stopped because a dike reached the surface. */
    record SprintEnded(double yearsDone, boolean atEruption) implements PlumbingEvent {}
}
