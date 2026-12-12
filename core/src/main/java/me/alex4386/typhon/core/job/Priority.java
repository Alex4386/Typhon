package me.alex4386.typhon.core.job;

/** The order jobs run in: all ready jobs of a higher priority get the budget before any of a lower one. */
public enum Priority {
    /** Work someone is waiting to see now (a command's reply, an explosion's blocks). */
    IMMEDIATE,
    /** Simulation work that must keep up with the clock. */
    HIGH,
    NORMAL,
    /** Work nothing waits on (a caldera ring, a report, a conversion). */
    LOW
}
