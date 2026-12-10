package me.alex4386.typhon.core.settings;

/** A setting has no explicit value anywhere and its default cannot be derived in this world. */
public final class UnresolvedSettingException extends RuntimeException {
    private final transient Setting setting;

    public UnresolvedSettingException(Setting setting, String where) {
        super(setting.key + " needs an explicit value in " + where);
        this.setting = setting;
    }

    public Setting setting() {
        return setting;
    }
}
