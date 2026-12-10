package me.alex4386.plugin.typhon.volcano.vent;

public enum VolcanoVentStatus {
    EXTINCT("EXTINCT", false),
    DORMANT("DORMANT", false),
    MINOR_ACTIVITY("MINOR_ACTIVITY", true),
    MAJOR_ACTIVITY("MAJOR_ACTIVITY", true),
    ERUPTION_IMMINENT("ERUPTION_IMMINENT", true),
    ERUPTING("ERUPTING", true);

    String string;
    boolean elevated;

    VolcanoVentStatus(String string, boolean elevated) {
        this.string = string;
        this.elevated = elevated;
    }

    public boolean hasElevatedActivity() {
        return this.elevated;
    }

    public String toString() {
        return this.string;
    }

    public static boolean isValidStatus(String string) {
        return getStatus(string) != null;
    }

    public static VolcanoVentStatus getStatus(String string) {
        for (VolcanoVentStatus status : VolcanoVentStatus.values()) {
            if (status.toString().equalsIgnoreCase(string)) {
                return status;
            }
        }

        return null;
    }

    public boolean isActive() {
        return !this.equals(EXTINCT);
    }

    public VolcanoVentStatus increase() {
        switch (this) {
            case EXTINCT:
                return EXTINCT;
            case DORMANT:
                return MINOR_ACTIVITY;
            case MINOR_ACTIVITY:
                return MAJOR_ACTIVITY;
            case MAJOR_ACTIVITY:
            case ERUPTION_IMMINENT:
            case ERUPTING:
            default:
                return ERUPTING;
        }
    }

    public VolcanoVentStatus decrease() {
        switch (this) {
            case EXTINCT:
                return EXTINCT;
            case DORMANT:
            case MINOR_ACTIVITY:
                return DORMANT;
            case MAJOR_ACTIVITY:
                return MINOR_ACTIVITY;
            case ERUPTING:
            case ERUPTION_IMMINENT:
            default:
                return MAJOR_ACTIVITY;
        }
    }
}
