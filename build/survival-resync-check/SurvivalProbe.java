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
public class SurvivalProbe {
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
        Object human = type("game.e").getConstructor(int.class, boolean.class, String.class).newInstance(0, true, "fixture");
        Object connection = cType.getConstructor(netType, java.net.Socket.class).newInstance(net, null);
        field(cType, "z").set(connection, human);
        field(cType, "p").setBoolean(connection, true);
        ((Collection<Object>) field(netType, "aM").get(net)).add(connection);
        Object base = type("game.units.d.e").getConstructor(boolean.class).newInstance(true);
        Class<?> unitType = type("game.units.am");
        field(unitType, "bX").set(base, human);
        ((Collection<Object>) field(unitType, "bE").get(null)).add(base);
        var update = MethodHandles.publicLookup().findVirtual(missionType, "c", MethodType.methodType(void.class, float.class));

        update.invoke(mission, 0.0f);
        check(ended.getBoolean(mission) != patched, "native mission must lose only without the repair while a valid base exists");
        check(binding.get(engine) == (patched ? human : hidden), "mission must bind only the original registered real team");
        check(host.get(net) == hidden, "network host was modified");
        if (!patched) {
            System.out.println("Baseline: hidden host caused actual native mission defeat with a connected human HQ");
            return;
        }
        MethodHandles.publicLookup().findVirtual(loaderType, "a", MethodType.methodType(boolean.class, type("gameFramework.j.k"), boolean.class, boolean.class, boolean.class));
        check(instrumented.contains(SAVE_OWNER) && instrumented.contains(MISSION_OWNER), "both native ASM hooks must load");
        var hook = (RedirectionListener) type("gameFramework.j.HessSurvivalResyncBinding").getField("INSTANCE").get(null);

        binding.set(engine, hidden); // The value assigned by the native resync loader.
        hook.invoke(loader, "load", null, true, false, true);
        check(binding.get(engine) == hidden, "ordinary save loading must not be adjusted");
        hook.invoke(loader, "load", null, true, true, true);
        check(binding.get(engine) == human && host.get(net) == hidden && !ended.getBoolean(mission), "resync tail must restore only the simulation binding");

        binding.set(engine, hidden);
        Field closing = field(cType, "b");
        closing.setBoolean(connection, true);
        hook.invoke(loader, "load", null, true, true, true);
        check(binding.get(engine) == hidden, "closing player must not be used as survival anchor");
        closing.setBoolean(connection, false);

        binding.set(engine, hidden);
        Field removed = field(unitType, "bV");
        removed.setBoolean(base, true);
        time.setInt(engine, 4000);
        triggerTime.setInt(mission, time.getInt(engine));
        update.invoke(mission, 0.0f);
        check(ended.getBoolean(mission), "the native loss rule must still run after the last HQ is gone");

        removed.setBoolean(base, false);
        hook.invoke(loader, "load", null, true, true, true);
        check(ended.getBoolean(mission), "the repair must never clear an existing defeat");
        System.out.println("Patched: both native hooks verified, active HQ survives the hidden-host reset, and genuine loss still occurs");
    }

    private static Class<?> type(String name) throws ClassNotFoundException {
        return Class.forName(ROOT + name, false, SurvivalProbe.class.getClassLoader());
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
