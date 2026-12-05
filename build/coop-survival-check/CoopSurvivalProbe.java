import java.lang.instrument.Instrumentation;
import java.lang.instrument.ClassFileTransformer;
import java.lang.invoke.MethodType;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Field;
import java.security.ProtectionDomain;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.HashSet;
import java.util.Set;
import net.rwhps.asm.agent.AsmAgent;
import net.rwhps.asm.api.listener.RedirectionListener;
import net.rwhps.asm.data.MethodTypeInfoValue;
import net.rwhps.asm.data.manager.ListenerRedirectionsDataManager;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnNode;

/** Isolated native engine check. No client, network listener, or live world. */
public class CoopSurvivalProbe {
    private static final String ROOT = "com.corrodinggames.rts.";
    private static final String SAVE_OWNER = "com/corrodinggames/rts/gameFramework/y";
    private static final String MISSION_OWNER = "com/corrodinggames/rts/gameFramework/n/f";
    private static final String SAVE_DESC = "(Lcom/corrodinggames/rts/gameFramework/j/k;ZZZ)Z";
    private static final Set<String> instrumented = new HashSet<>();

    public static void premain(String args, Instrumentation instrumentation) throws Exception {
        if (!"baseline".equals(args)) {
            var hook = type("gameFramework.j.HessSurvivalResyncBinding").asSubclass(RedirectionListener.class);
            ListenerRedirectionsDataManager.addPartialMethodListener(new MethodTypeInfoValue(
                SAVE_OWNER, "a", SAVE_DESC, false, hook), null);
            ListenerRedirectionsDataManager.addPartialMethodListener(new MethodTypeInfoValue(
                MISSION_OWNER, "c", "(F)V", true, hook), null);
            AsmAgent.agentmain(instrumentation);
        }
        instrumentation.addTransformer(new ClassFileTransformer() {
            @Override public byte[] transform(ClassLoader l, String name, Class<?> type, ProtectionDomain domain, byte[] bytes) {
                if ((SAVE_OWNER.equals(name) || MISSION_OWNER.equals(name)) && new String(bytes, StandardCharsets.ISO_8859_1)
                        .contains("HessSurvivalResyncBinding")) instrumented.add(name);
                if (!"com/corrodinggames/rts/gameFramework/f/g".equals(name)) return null;
                // Only the UI callback is a fixture stub. The native mission code still sets its
                // actual defeat flag before calling it. The desktop shim has no UI assets here.
                var node = new ClassNode();
                new ClassReader(bytes).accept(node, 0);
                node.methods.stream().filter(m -> m.name.equals("H") && m.desc.equals("()V")).forEach(m -> {
                    m.instructions.clear();
                    m.instructions.add(new InsnNode(Opcodes.RETURN));
                    m.tryCatchBlocks.clear();
                    m.localVariables = null;
                });
                var writer = new ClassWriter(0);
                node.accept(writer);
                return writer.toByteArray();
            }
        });
    }

    @SuppressWarnings("unchecked")
    public static void main(String[] args) throws Throwable {
        boolean patched = args.length == 0;
        Class.forName("android.os.Looper").getMethod("a").invoke(null);
        Class<?> engineType = type("gameFramework.l");
        Class<?> teamType = type("game.n");
        Class<?> netType = type("gameFramework.j.ad");
        Class<?> cType = type("gameFramework.j.c");
        Class<?> missionType = type("gameFramework.n.f");
        Object context = Class.forName("android.content.ServerContext").getConstructor().newInstance();
        Object engine = type("game.i").getConstructor(Class.forName("android.content.Context")).newInstance(context);
        Object net = netType.getConstructor().newInstance();
        Field binding = field(engineType, "bs");
        Field host = field(netType, "z");
        Object hidden = field(teamType, "i").get(null);
        field(engineType, "bX").set(engine, net);
        for (String name : new String[] { "B", "C", "aW" }) field(netType, name).setBoolean(net, true);
        host.set(net, hidden);
        binding.set(engine, hidden);
        var loaderType = type("gameFramework.y");
        Object loader = loaderType.getConstructor().newInstance();
        field(engineType, "ca").set(engine, loader);
        field(engineType, "cb").set(engine, type("gameFramework.ba").getConstructor().newInstance());
        field(engineType, "bS").set(engine, type("gameFramework.f.g").getConstructor().newInstance());
        field(engineType, "dt").setBoolean(engine, true); // Isolate the native survival-HQ predicate.
        Field time = field(engineType, "by");
        time.setInt(engine, 2000);
        Object mission = missionType.getConstructor().newInstance();
        field(engineType, "ce").set(engine, mission);
        field(missionType, "k").setBoolean(mission, true);
        Field triggerTime = field(missionType, "b");
        triggerTime.setInt(mission, time.getInt(engine)); // Skip unrelated map triggers.
        field(missionType, "z").setFloat(mission, 3000.0f); // Do not spawn an enemy wave.
        Field ended = field(missionType, "m");
        var teamCtor = type("game.e").getConstructor(int.class, boolean.class, String.class);
        Object teammateZero = teamCtor.newInstance(0, true, "ally-zero");
        Object teammateTwo = teamCtor.newInstance(2, true, "ally-two");
        Object enemy = teamCtor.newInstance(1, true, "enemy-one");
        Field alliance = field(teamType, "r");
        alliance.setInt(teammateZero, 2);
        alliance.setInt(teammateTwo, 2);
        alliance.setInt(enemy, 3);
        field(teamType, "w").setBoolean(enemy, true);

        String roomPackage = "net.rwhps.server.game.room.";
        String enginePackage = "net.rwhps.server.plugin.internal.headless.inject.core.";
        var rosterType = Class.forName(roomPackage + "SurvivalHumanRoster");
        Object companion = rosterType.getField("Companion").get(null);
        var capture = companion.getClass().getMethod("capture", Iterable.class);
        var side = java.util.List.of(new kotlin.Pair<>(0, 2), new kotlin.Pair<>(2, 2));
        Object roster = capture.invoke(companion, side);
        var roomType = Class.forName(roomPackage + "ServerRoom");
        var roomCtor = roomType.getConstructor(boolean.class, rosterType);
        var moduleType = Class.forName(enginePackage + "FixtureModule");
        var moduleCtor = moduleType.getConstructor(roomType);
        var gameEngine = Class.forName(enginePackage + "GameEngine");
        var gameSingleton = gameEngine.getField("INSTANCE").get(null);
        var setModule = gameEngine.getMethod("setStatisticsModuleOrNull", moduleType);
        setModule.invoke(gameSingleton, moduleCtor.newInstance(roomCtor.newInstance(true, roster)));

        var unitType = type("game.units.am");
        var baseCtor = type("game.units.d.e").getConstructor(boolean.class);
        Object baseZero = baseCtor.newInstance(true);
        Object baseTwo = baseCtor.newInstance(true);
        Object baseEnemy = baseCtor.newInstance(true);
        var owner = field(unitType, "bX");
        owner.set(baseZero, teammateZero);
        owner.set(baseTwo, teammateTwo);
        owner.set(baseEnemy, enemy);
        var units = (Collection<Object>) field(unitType, "bE").get(null);
        units.add(baseZero);
        units.add(baseTwo);
        units.add(baseEnemy);
        var update = MethodHandles.publicLookup().findVirtual(missionType, "c", MethodType.methodType(void.class, float.class));
        binding.set(engine, teammateTwo);
        update.invoke(mission, 0.0f);
        check(binding.get(engine) == teammateTwo && !ended.getBoolean(mission), "keep the valid binding even with a lower slot alive");

        Field removed = field(unitType, "bV");
        removed.setBoolean(baseTwo, true);
        time.setInt(engine, 4000);
        triggerTime.setInt(mission, time.getInt(engine));
        update.invoke(mission, 0.0f);
        check(ended.getBoolean(mission) != patched, "native mission should lose only without allied HQ handoff");
        if (!patched) {
            System.out.println("Baseline: one participant lost their HQ and caused native defeat despite a living ally HQ");
            return;
        }
        check(binding.get(engine) == teammateZero && host.get(net) == hidden, "an ally, not the network host, must take over");
        MethodHandles.publicLookup().findVirtual(loaderType, "a", MethodType.methodType(boolean.class, type("gameFramework.j.k"), boolean.class, boolean.class, boolean.class));
        check(instrumented.contains(SAVE_OWNER) && instrumented.contains(MISSION_OWNER), "both native ASM hooks must load");
        var hook = (RedirectionListener) type("gameFramework.j.HessSurvivalResyncBinding").getField("INSTANCE").get(null);

        binding.set(engine, hidden);
        hook.invoke(loader, "load", null, true, false, true);
        check(binding.get(engine) == hidden, "ordinary save loading must not be adjusted");
        hook.invoke(loader, "load", null, true, true, true);
        check(binding.get(engine) == teammateZero, "resync must restore an eligible ally even while their connection is absent");

        binding.set(engine, hidden);
        Field nativeSurvival = field(missionType, "k");
        nativeSurvival.setBoolean(mission, false);
        hook.invoke(loader, "load", null, true, true, true);
        check(binding.get(engine) == hidden, "non-survival games must remain unchanged");
        nativeSurvival.setBoolean(mission, true);
        Object mixed = capture.invoke(companion, java.util.List.of(new kotlin.Pair<>(0, 2), new kotlin.Pair<>(1, 3)));
        setModule.invoke(gameSingleton, moduleCtor.newInstance(roomCtor.newInstance(true, mixed)));
        hook.invoke(loader, "load", null, true, true, true);
        check(binding.get(engine) == hidden, "opposing human alliances must remain unchanged");
        setModule.invoke(gameSingleton, moduleCtor.newInstance(roomCtor.newInstance(true, roster)));

        removed.setBoolean(baseZero, true);
        binding.set(engine, enemy);
        time.setInt(engine, 6000);
        triggerTime.setInt(mission, time.getInt(engine));
        update.invoke(mission, 0.0f);
        check(ended.getBoolean(mission), "an enemy HQ must not prevent genuine allied defeat");
        check(!removed.getBoolean(baseEnemy) && host.get(net) == hidden, "enemy HQ and network host should be unchanged");
        System.out.println("Patched: live binding preserved, surviving ally takes over, reload restores same alliance, PvP untouched, enemy alone cannot prevent defeat");
    }

    private static Class<?> type(String name) throws ClassNotFoundException {
        return Class.forName(ROOT + name, false, CoopSurvivalProbe.class.getClassLoader());
    }

    private static Field field(Class<?> type, String name) throws Exception {
        Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}
