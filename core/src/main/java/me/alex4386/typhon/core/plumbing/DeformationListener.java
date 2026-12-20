package me.alex4386.typhon.core.plumbing;

/**
 * Told when the ground's deformation moved a block column ({@link DeformationWriter}): the blocks
 * from {@code fromY} up rose or sank by {@code dy}, as
 * {@link me.alex4386.typhon.core.platform.HostWorld#shiftColumn} says. Called on the thread that
 * flushed the move, under the world lock, after the written offset took it. What stood on the
 * column (deposit entries, the floor the reads hold, vents) follows here.
 */
public interface DeformationListener {
    void moved(int x, int z, int fromY, int dy);

    /**
     * A crack's blocks were written at a column: opened (air from {@code topY} down) or closed (its
     * ground back up to {@code topY}). Called once the receipt of its top block came, on the same thread.
     */
    default void cracked(int x, int z, int topY, boolean opened) {}
}
