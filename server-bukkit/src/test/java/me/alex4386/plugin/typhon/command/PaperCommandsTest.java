package me.alex4386.plugin.typhon.command;

import static org.junit.jupiter.api.Assertions.*;

import me.alex4386.typhon.core.command.CommandTree;
import me.alex4386.typhon.core.command.HostActions;
import me.alex4386.typhon.core.command.Node;
import me.alex4386.typhon.core.command.Permission;
import me.alex4386.typhon.core.command.PermissionsYaml;
import me.alex4386.typhon.core.command.TyphonCommands;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/** The plugin registers the core's tree as it is, and its paper-plugin.yml declares exactly the tree's permissions. */
class PaperCommandsTest {
    @Test
    void thePluginRunsEveryVerbOfTheTree() {
        PaperActions actions = new PaperActions();
        // all but the conversion of the mod's blocks: the plugin never places them
        for (HostActions.Verb verb : HostActions.Verb.values())
            assertEquals(verb != HostActions.Verb.PALETTE, actions.supports(verb), verb + (verb == HostActions.Verb.PALETTE ? " is the mod's" : " is the plugin's"));
        CommandTree tree = TyphonCommands.build(actions);
        for (Node n : tree.all()) assertEquals(!n.path().startsWith("/typhon palette"), tree.visible(n), n.path() + " is shown on Paper unless it is the mod's");
        // the tree Paper walks is the one the core defines
        Set<String> paper = new TreeSet<>(), core = new TreeSet<>();
        for (Node n : tree.all()) paper.add(n.path());
        for (Node n : TyphonCommands.build(PermissionsYaml.nowhere()).all()) core.add(n.path());
        assertEquals(core, paper);
    }

    @Test
    void paperPluginYmlDeclaresTheTreesPermissions() throws Exception {
        File file = new File("build/resources/main/paper-plugin.yml");
        assertTrue(file.isFile(), "processResources wrote " + file.getAbsolutePath());
        YamlConfiguration yml = new YamlConfiguration();
        yml.options().pathSeparator('/'); // the permission names have dots
        yml.load(file);
        assertFalse(yml.contains("commands"), "the commands are registered through Brigadier, not plugin.yml");
        ConfigurationSection perms = yml.getConfigurationSection("permissions");
        assertNotNull(perms);
        Map<String, Permission> nodes = PermissionsYaml.nodes(TyphonCommands.build(PermissionsYaml.nowhere()));
        Set<String> declared = new TreeSet<>(perms.getKeys(false));
        Set<String> expected = new TreeSet<>(nodes.keySet());
        expected.add("typhon.*");
        assertEquals(expected, declared);
        for (Map.Entry<String, Permission> e : nodes.entrySet()) {
            String def = String.valueOf(perms.get(e.getKey() + "/default"));
            assertEquals(e.getValue().grant() == Permission.Grant.EVERYONE ? "true" : "op", def, e.getKey());
        }
        assertTrue(perms.getBoolean("typhon.volcano/children/typhon.volcano.start"), "a parent grants its children");
    }
}
