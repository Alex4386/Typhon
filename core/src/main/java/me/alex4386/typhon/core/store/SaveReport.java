package me.alex4386.typhon.core.store;

/**
 * What one {@link WorldStore#save()} did.
 *
 * @param sequence the save sequence the written files carry; unchanged if nothing was dirty
 * @param regionsWritten region files queued for writing
 * @param regionsDeleted region files deleted because their region became empty
 * @param filesWritten JSON files queued (volcanoes and world.json)
 * @param bytes size of the regions serialised, before compression (the JSON files are encoded on the writer, not counted)
 * @param nanos time spent on the calling thread
 * @param failures writes that failed since the last report (they are logged when they happen)
 */
public record SaveReport(long sequence, int regionsWritten, int regionsDeleted, int filesWritten, long bytes,
                         long nanos, int failures) {
    public boolean wroteAnything() {
        return regionsWritten + regionsDeleted + filesWritten > 0;
    }
}
