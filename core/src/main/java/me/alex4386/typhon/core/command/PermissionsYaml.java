package me.alex4386.typhon.core.command;

import me.alex4386.typhon.core.settings.SetResult;
import me.alex4386.typhon.core.settings.Setting;
import me.alex4386.typhon.core.settings.SettingsLayer;
import me.alex4386.typhon.core.settings.WorldProfile;
import me.alex4386.typhon.core.world.WorldRuntime;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * The {@code permissions:} section of the Paper plugin's {@code paper-plugin.yml}, generated from the
 * command tree by the build: every node with who has it by default and its children, so that a
 * parent node grants what is under it, and {@code typhon.*} grants all.
 */
public final class PermissionsYaml {
    private PermissionsYaml() {}

    /** Permissions that guard no command, with their descriptions: what a remote session may see. */
    public static final Map<String, String> EXTRA = Map.of("typhon.web.view", "view the scene in the web app (its own commands keep their permissions)");

    /** A host with no world: enough to build the tree and read its permissions. */
    public static CommandHost nowhere() {
        return new CommandHost() {
            @Override
            public String hostName() {
                return "none";
            }

            @Override
            public String version() {
                return "";
            }

            @Override
            public Collection<WorldRuntime> runtimes() {
                return List.of();
            }

            @Override
            public SettingsLayer globalSettings() {
                return new SettingsLayer(SettingsLayer.Level.GLOBAL, "global", null, WorldProfile.NONE);
            }

            @Override
            public SetResult setGlobal(Setting setting, double value) {
                return new SetResult(false, List.of("no host"));
            }
        };
    }

    /** Every declared node: those of the tree and every prefix of them, with its default and description. */
    public static Map<String, Permission> nodes(CommandTree tree) {
        Map<String, Permission> all = new TreeMap<>();
        Map<String, String> help = new TreeMap<>();
        for (Node n : tree.all()) {
            if (!n.ownPermission()) continue;
            Permission p = n.permission();
            all.putIfAbsent(p.node(), p);
            help.putIfAbsent(p.node(), n.help());
        }
        for (String node : EXTRA.keySet()) all.putIfAbsent(node, Permission.op(node));
        for (String node : new ArrayList<>(all.keySet())) {
            for (int dot = node.lastIndexOf('.'); dot > 0; dot = node.lastIndexOf('.', dot - 1)) all.putIfAbsent(node.substring(0, dot), Permission.op(node.substring(0, dot)));
        }
        return all;
    }

    /** The YAML text, indented under {@code permissions:}. */
    public static String yaml(CommandTree tree) {
        Map<String, Permission> nodes = nodes(tree);
        Map<String, String> help = new TreeMap<>();
        for (Node n : tree.all()) if (n.ownPermission()) help.putIfAbsent(n.permission().node(), n.path() + ": " + n.help());
        help.putAll(EXTRA);
        StringBuilder b = new StringBuilder("permissions:\n");
        b.append("  typhon.*:\n    description: \"Every Typhon command\"\n    default: op\n    children:\n");
        for (String node : nodes.keySet()) if (!node.contains(".")) b.append("      ").append(node).append(": true\n");
        for (Map.Entry<String, Permission> e : nodes.entrySet()) {
            String node = e.getKey();
            b.append("  ").append(node).append(":\n");
            String text = help.getOrDefault(node, "Every command under " + node.replace('.', ' '));
            b.append("    description: \"").append(text.replace("\"", "'")).append("\"\n");
            b.append("    default: ").append(e.getValue().grant() == Permission.Grant.EVERYONE ? "true" : "op").append('\n');
            List<String> children = new ArrayList<>();
            for (String other : nodes.keySet()) {
                if (other.startsWith(node + ".") && other.indexOf('.', node.length() + 1) < 0) children.add(other);
            }
            if (!children.isEmpty()) {
                b.append("    children:\n");
                for (String c : children) b.append("      ").append(c).append(": true\n");
            }
        }
        return b.toString();
    }

    /** Writes the section to the file given. */
    public static void main(String[] args) throws IOException {
        Path out = Path.of(args[0]);
        Files.createDirectories(out.getParent());
        Files.writeString(out, yaml(TyphonCommands.build(nowhere())), StandardCharsets.UTF_8);
    }
}
