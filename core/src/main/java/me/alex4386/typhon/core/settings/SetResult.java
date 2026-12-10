package me.alex4386.typhon.core.settings;

import java.util.List;

/**
 * What a {@link SettingsLayer#set} did.
 *
 * @param applied false when the value was refused; the first warning says why
 * @param warnings lines for the admin, to be shown as they are
 */
public record SetResult(boolean applied, List<String> warnings) {
    public SetResult {
        warnings = List.copyOf(warnings);
    }

    static SetResult ok() {
        return new SetResult(true, List.of());
    }

    static SetResult refused(String reason) {
        return new SetResult(false, List.of(reason));
    }
}
