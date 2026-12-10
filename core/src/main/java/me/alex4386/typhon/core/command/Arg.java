package me.alex4386.typhon.core.command;

import me.alex4386.typhon.core.physics.EruptionClassifier;
import me.alex4386.typhon.core.settings.Durations;
import me.alex4386.typhon.core.settings.Setting;
import me.alex4386.typhon.core.settings.Settings;
import me.alex4386.typhon.core.world.WorldRuntime;
import me.alex4386.typhon.core.world.WorldVolcano;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;

/**
 * One argument of a command: how it reads its tokens and what it suggests. Most take one token; a
 * position takes {@code at <x> <y> <z> [world]}, a duration target {@code for <duration>} or
 * {@code indefinite}, text the rest of the line.
 */
public abstract class Arg<T> {
    /** What a parser sees: who runs the command, the host, and what was parsed before. */
    public record Ctx(Sender sender, CommandHost host, Args args) {}

    /** A parsed position: block coordinates and the world. */
    public record Position(int x, int y, int z, String world) {}

    /** A duration target: seconds of the physical clock, or infinite for indefinite. */
    public record Target(double seconds) {
        public boolean indefinite() {
            return Double.isInfinite(seconds);
        }
    }

    public final String name;
    public final boolean optional;
    /** What the usage shows inside the brackets instead of the name, or null. */
    String label;

    protected Arg(String name, boolean optional) {
        this.name = name;
        this.optional = optional;
    }

    /** Shows {@code shape} in usage lines instead of the argument's name ({@code [manual|reservoir|<style>]}). */
    public Arg<T> as(String shape) {
        this.label = shape;
        return this;
    }

    /** How the argument is shown in a usage line: {@code <name>} or {@code [name]}. */
    public String usage() {
        return optional ? "[" + shape() + "]" : "<" + shape() + ">";
    }

    /** The inside of the usage brackets. */
    protected String shape() {
        return label != null ? label : name;
    }

    /** Reads the argument at the cursor and advances it. */
    public abstract T parse(Ctx ctx, Cursor cursor) throws CommandException;

    /** Suggestions for a token being typed at this argument. */
    public List<String> suggest(Ctx ctx, String prefix) {
        return List.of();
    }

    /** Whether the argument takes every token to the end of the line. */
    public boolean greedy() {
        return false;
    }

    /** A copy that may be left out. */
    public abstract Arg<T> opt();

    static List<String> filter(List<String> all, String prefix) {
        String p = prefix.toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        for (String s : all) if (s.toLowerCase(Locale.ROOT).startsWith(p)) out.add(s);
        return out;
    }

    static String need(Arg<?> arg, Cursor c) throws CommandException {
        if (!c.more()) throw new CommandException("missing " + arg.usage());
        return c.next();
    }

    // ---- kinds ----

    /** A free word (a new name). */
    public static Arg<String> word(String name) {
        return new Simple<>(name, false, (ctx, t) -> t, ctx -> List.of());
    }

    /** A free word that is not {@code at}, so that a position may follow it: a label. */
    public static Arg<String> label(String name) {
        return new Simple<>(name, false, (ctx, t) -> {
            if (t.equalsIgnoreCase("at")) throw new CommandException("a label cannot be \"at\"");
            return t;
        }, ctx -> List.of());
    }

    /** One of fixed words. */
    public static Arg<String> choice(String name, String... choices) {
        List<String> list = List.of(choices);
        return new Simple<>(name, false, (ctx, t) -> {
            for (String c : list) if (c.equalsIgnoreCase(t)) return c;
            throw new CommandException(t + " is not one of " + String.join(", ", list));
        }, ctx -> list) {
            @Override
            protected String shape() {
                return String.join("|", list);
            }
        };
    }

    /** One of words a supplier gives (names of things that exist now). */
    public static Arg<String> choice(String name, Function<Ctx, List<String>> choices) {
        return new Simple<>(name, false, (ctx, t) -> {
            for (String c : choices.apply(ctx)) if (c.equalsIgnoreCase(t)) return c;
            throw new CommandException("there is no " + name + " " + t);
        }, choices);
    }

    /** A number within a range. */
    public static Arg<Double> number(String name, double min, double max) {
        return new Simple<>(name, false, (ctx, t) -> {
            double d;
            try {
                d = Double.parseDouble(t);
            } catch (NumberFormatException e) {
                throw new CommandException(name + " is a number, not " + t);
            }
            if (!(d >= min && d <= max)) throw new CommandException(name + " must be between " + ConfigNode.fmt(min) + " and " + ConfigNode.fmt(max));
            return d;
        }, ctx -> List.of());
    }

    /** A whole number within a range. */
    public static Arg<Integer> integer(String name, int min, int max) {
        return new Simple<>(name, false, (ctx, t) -> {
            int i;
            try {
                i = Integer.parseInt(t);
            } catch (NumberFormatException e) {
                throw new CommandException(name + " is a whole number, not " + t);
            }
            if (i < min || i > max) throw new CommandException(name + " must be between " + min + " and " + max);
            return i;
        }, ctx -> List.of());
    }

    /** {@code on} or {@code off}. */
    public static Arg<Boolean> toggle(String name) {
        return new Simple<>(name, false, (ctx, t) -> {
            if (t.equalsIgnoreCase("on")) return true;
            if (t.equalsIgnoreCase("off")) return false;
            throw new CommandException(name + " is on or off, not " + t);
        }, ctx -> List.of("on", "off")) {
            @Override
            protected String shape() {
                return "on|off";
            }
        };
    }

    /** An existing volcano in any loaded world. */
    public static Arg<WorldVolcano> volcano(String name) {
        return new Simple<>(name, false, (ctx, t) -> {
            WorldVolcano v = ctx.host().volcano(t);
            if (v == null) throw new CommandException("there is no volcano named " + t);
            return v;
        }, ctx -> {
            List<String> names = new ArrayList<>();
            for (WorldVolcano v : ctx.host().volcanoes()) names.add(v.name());
            return names;
        });
    }

    /** A vent of the volcano parsed before (argument {@code volcano}). */
    public static Arg<String> vent(String name) {
        return new Simple<>(name, false, (ctx, t) -> {
            WorldVolcano v = ctx.args().get("volcano");
            if (v == null || v.vent(t) == null) throw new CommandException("there is no vent " + t + (v == null ? "" : " on " + v.name()));
            return v.vent(t).name();
        }, ctx -> {
            WorldVolcano v = ctx.args().get("volcano");
            List<String> names = new ArrayList<>();
            if (v != null) for (WorldVolcano.Vent vent : v.vents()) names.add(vent.name());
            return names;
        });
    }

    /** A loaded world. */
    public static Arg<WorldRuntime> world(String name) {
        return new Simple<>(name, false, (ctx, t) -> {
            WorldRuntime r = ctx.host().runtime(t);
            if (r == null) throw new CommandException("there is no loaded world named " + t);
            return r;
        }, ctx -> {
            List<String> names = new ArrayList<>();
            for (WorldRuntime r : ctx.host().runtimes()) names.add(r.name());
            return names;
        });
    }

    /** An eruption style. */
    public static Arg<EruptionClassifier.Style> style(String name) {
        return new Simple<>(name, false, (ctx, t) -> {
            for (EruptionClassifier.Style s : EruptionClassifier.Style.values()) if (s.name().equalsIgnoreCase(t)) return s;
            throw new CommandException(t + " is not a style: " + String.join(", ", ConfigNodes.STYLES));
        }, ctx -> ConfigNodes.STYLES) {
            @Override
            protected String shape() {
                return "style";
            }
        };
    }

    /** A setting key (any scope). */
    public static Arg<Setting> setting(String name) {
        return new Simple<>(name, false, (ctx, t) -> {
            Setting s = Settings.byKey(t);
            if (s == null) throw new CommandException("there is no setting named " + t);
            return s;
        }, ctx -> {
            List<String> keys = new ArrayList<>();
            for (Setting s : Settings.all()) keys.add(s.key);
            return keys;
        });
    }

    /** A key under {@code set}: a setting of volcano scope, or a node of the kind. */
    public static Arg<String> key(String name, ConfigNode.Kind kind) {
        return new Simple<>(name, false, (ctx, t) -> {
            if (ConfigNodes.get(kind, t) != null) return t;
            Setting s = Settings.byKey(t);
            if (s != null) {
                if (kind == ConfigNode.Kind.VENT) throw new CommandException(t + " is a setting of the volcano: /volcano <v> set " + t);
                if (s.scope != Setting.Scope.VOLCANO) throw new CommandException(t + " cannot be set per volcano: /typhon settings world " + t);
                return t;
            }
            throw new CommandException("there is no " + (kind == ConfigNode.Kind.VENT ? "vent node" : "setting or volcano node") + " named " + t);
        }, ctx -> {
            List<String> keys = new ArrayList<>();
            if (kind == ConfigNode.Kind.VOLCANO) for (Setting s : Settings.all()) if (s.scope == Setting.Scope.VOLCANO) keys.add(s.key);
            for (ConfigNode n : ConfigNodes.all(kind)) keys.add(n.key());
            return keys;
        });
    }

    /** A value of a setting or a node, or {@code inherit}; checked by the executor, which knows the key. */
    public static Arg<String> value(String name) {
        return new Simple<>(name, false, (ctx, t) -> t, ctx -> List.of("inherit")) {
            @Override
            protected String shape() {
                return "value|inherit";
            }
        };
    }

    /** The rest of the line. */
    public static Arg<String> text(String name) {
        return new Arg<>(name, false) {
            @Override
            public String parse(Ctx ctx, Cursor cursor) throws CommandException {
                if (!cursor.more()) throw new CommandException("missing " + usage());
                return cursor.rest();
            }

            @Override
            public boolean greedy() {
                return true;
            }

            @Override
            public Arg<String> opt() {
                Arg<String> self = this;
                return new Arg<>(name, true) {
                    @Override
                    public String parse(Ctx ctx, Cursor cursor) throws CommandException {
                        return self.parse(ctx, cursor);
                    }

                    @Override
                    public boolean greedy() {
                        return true;
                    }

                    @Override
                    public Arg<String> opt() {
                        return this;
                    }
                };
            }
        };
    }

    /** A duration of the physical clock: {@code 90m}, {@code 6h}, {@code 3d}, {@code 2y}, {@code 12000t}. */
    public static Arg<Double> duration(String name) {
        return new Simple<>(name, false, (ctx, t) -> {
            double s = Durations.parse(t, secondsPerTick(ctx));
            if (!(s > 0)) throw new CommandException(t + " is not a duration: a number with s, m, h, d or y (physical time) or t (ticks)");
            return s;
        }, ctx -> List.of("1h", "6h", "1d", "3d", "1y")) {
            @Override
            protected String shape() {
                return "duration";
            }
        };
    }

    /** A duration, or {@code indefinite} (infinite seconds). */
    public static Arg<Double> span(String name) {
        return new Simple<>(name, false, (ctx, t) -> {
            if (t.equalsIgnoreCase("indefinite")) return Double.POSITIVE_INFINITY;
            double s = Durations.parse(t, secondsPerTick(ctx));
            if (!(s > 0)) throw new CommandException(t + " is not a duration (s, m, h, d, y or t) or indefinite");
            return s;
        }, ctx -> List.of("indefinite", "1h", "6h", "1d", "3d")) {
            @Override
            protected String shape() {
                return "duration|indefinite";
            }
        };
    }

    /** {@code for <duration>} or {@code indefinite}. */
    public static Arg<Target> target(String name) {
        return new Arg<>(name, false) {
            @Override
            protected String shape() {
                return "for <duration>|indefinite";
            }

            @Override
            public Target parse(Ctx ctx, Cursor cursor) throws CommandException {
                String t = need(this, cursor);
                if (t.equalsIgnoreCase("indefinite")) return new Target(Double.POSITIVE_INFINITY);
                if (!t.equalsIgnoreCase("for")) throw new CommandException("expected \"for <duration>\" or \"indefinite\", not " + t);
                String d = need(this, cursor);
                double s = Durations.parse(d, secondsPerTick(ctx));
                if (!(s > 0)) throw new CommandException(d + " is not a duration: a number with s, m, h, d or y (physical time) or t (ticks)");
                return new Target(s);
            }

            @Override
            public List<String> suggest(Ctx ctx, String prefix) {
                return filter(List.of("for", "indefinite"), prefix);
            }

            @Override
            public Arg<Target> opt() {
                Arg<Target> self = this;
                return new Arg<>(name, true) {
                    @Override
                    protected String shape() {
                        return self.shape();
                    }

                    @Override
                    public Target parse(Ctx ctx, Cursor cursor) throws CommandException {
                        return self.parse(ctx, cursor);
                    }

                    @Override
                    public List<String> suggest(Ctx ctx, String prefix) {
                        return self.suggest(ctx, prefix);
                    }

                    @Override
                    public Arg<Target> opt() {
                        return this;
                    }
                };
            }
        };
    }

    /** {@code scale.time} where a duration is meant: the volcano's if one was parsed, else the sender's world's, else the server's. */
    static double secondsPerTick(Ctx ctx) {
        WorldVolcano v = ctx.args().get("volcano");
        if (v != null) return v.settings.get(Settings.SCALE_TIME);
        WorldRuntime r = ctx.sender().world() == null ? null : ctx.host().runtime(ctx.sender().world());
        return (r != null ? r.settings : ctx.host().globalSettings()).get(Settings.SCALE_TIME);
    }

    /**
     * {@code at <x> <y> <z> [world]}: required from the console and the web, optional for a player
     * (whose position it is without it; {@code ~} is relative to it).
     */
    public static Arg<Position> position() {
        return new PositionArg(true);
    }

    private static final class PositionArg extends Arg<Position> {
        PositionArg(boolean optional) {
            super("at", optional);
        }

        @Override
        protected String shape() {
            return "at <x> <y> <z> [world]";
        }

        @Override
        public Position parse(Ctx ctx, Cursor cursor) throws CommandException {
            String at = need(this, cursor);
            if (!at.equalsIgnoreCase("at")) throw new CommandException("expected \"at <x> <y> <z> [world]\", not " + at);
            Sender s = ctx.sender();
            int x = coordinate(need(this, cursor), s.placed() ? s.x() : Double.NaN, "x");
            int y = coordinate(need(this, cursor), s.placed() ? s.y() : Double.NaN, "y");
            int z = coordinate(need(this, cursor), s.placed() ? s.z() : Double.NaN, "z");
            String world = s.world();
            if (cursor.more() && ctx.host().runtime(cursor.peek()) != null) world = cursor.next();
            if (world == null) throw new CommandException("give the world too: at <x> <y> <z> <world>");
            return new Position(x, y, z, world);
        }

        private static int coordinate(String t, double here, String axis) throws CommandException {
            try {
                if (t.startsWith("~")) {
                    if (here != here) throw new CommandException("~ needs a position; the console and the web give numbers");
                    return (int) Math.floor(here + (t.length() > 1 ? Double.parseDouble(t.substring(1)) : 0));
                }
                return (int) Math.floor(Double.parseDouble(t));
            } catch (NumberFormatException e) {
                throw new CommandException(axis + " is a number, not " + t);
            }
        }

        @Override
        public List<String> suggest(Ctx ctx, String prefix) {
            return filter(List.of("at"), prefix);
        }

        @Override
        public Arg<Position> opt() {
            return this;
        }
    }

    /** The position a command acts at: the {@code at} argument, else the sender's own; an error for a sender without one. */
    public static Position where(Sender sender, Args args) throws CommandException {
        Position p = args.get("at");
        if (p != null) return p;
        if (!sender.placed()) throw new CommandException("from the console or the web give the position: at <x> <y> <z> <world>");
        return new Position((int) Math.floor(sender.x()), (int) Math.floor(sender.y()), (int) Math.floor(sender.z()), sender.world());
    }

    /** A player name (the host checks that the player is online). */
    public static Arg<String> player(String name) {
        return new Simple<>(name, false, (ctx, t) -> t, ctx -> List.of());
    }

    // ---- one-token arguments ----

    interface Parser<T> {
        T parse(Ctx ctx, String token) throws CommandException;
    }

    static class Simple<T> extends Arg<T> {
        private final Parser<T> parser;
        private final Function<Ctx, List<String>> suggestions;

        Simple(String name, boolean optional, Parser<T> parser, Function<Ctx, List<String>> suggestions) {
            super(name, optional);
            this.parser = parser;
            this.suggestions = suggestions;
        }

        @Override
        public T parse(Ctx ctx, Cursor cursor) throws CommandException {
            return parser.parse(ctx, need(this, cursor));
        }

        @Override
        public List<String> suggest(Ctx ctx, String prefix) {
            return filter(suggestions.apply(ctx), prefix);
        }

        @Override
        public Arg<T> opt() {
            Simple<T> self = this;
            return new Simple<>(name, true, parser, suggestions) {
                @Override
                protected String shape() {
                    return self.shape();
                }
            };
        }
    }
}
