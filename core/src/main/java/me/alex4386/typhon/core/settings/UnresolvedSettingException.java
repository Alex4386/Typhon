package me.alex4386.typhon.core.settings;

/** A setting has no explicit value anywhere and its default cannot be derived in this world. */
public final class UnresolvedSettingException extends RuntimeException {
    private final transient Setting setting;

    public UnresolvedSettingException(Setting setting, String where) {
        this(setting, where, null);
    }

    /** @param why what keeps the default from being derived, or null */
    public UnresolvedSettingException(Setting setting, String where, String why) {
        super(setting.key + " needs an explicit value in " + where + (why == null ? "" : ": " + why));
        this.setting = setting;
    }

    public Setting setting() {
        return setting;
    }
}
