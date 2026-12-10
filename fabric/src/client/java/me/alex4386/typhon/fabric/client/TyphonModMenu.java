package me.alex4386.typhon.fabric.client;

import com.terraformersmc.modmenu.api.ConfigScreenFactory;
import com.terraformersmc.modmenu.api.ModMenuApi;

/** ModMenu's way to the config screen. Only loaded when ModMenu is installed. */
public final class TyphonModMenu implements ModMenuApi {
    @Override
    public ConfigScreenFactory<?> getModConfigScreenFactory() {
        return TyphonConfigScreen::new;
    }
}
