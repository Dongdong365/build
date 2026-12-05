import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

/** The reference engine computes the decision and log text; only chat and snapshot I/O are replaced. */
public final class AutoResyncProbe {
    private static final String ROOT = "com.corrodinggames.rts.";
    private static final String PROPERTY = "cnkd.testResync";
    private static final List<String> messages = new ArrayList<>();
    private static int sends;
    private static boolean failBeforeSave;
    private static boolean failDuringSave;

    public static void premain(String args, Instrumentation instrumentation) {
        instrumentation.addTransformer(new ClassFileTransformer() {
            public byte[] transform(ClassLoader loader, String name, Class<?> type, ProtectionDomain domain, byte[] bytes) {
                if (!"com/corrodinggames/rts/gameFramework/j/ad".equals(name)) return null;
                ClassReader reader = new ClassReader(bytes);
                ClassNode node = new ClassNode();
                reader.accept(node, 0);
                for (var m : node.methods) {
                    boolean log = m.name.equals("j") && m.desc.equals("(Ljava/lang/String;)V");
                    boolean save = m.name.equals("a") && m.desc.equals("(ZZZ)V");
                    if (!log && !save) continue;
                    m.instructions.clear();
                    m.localVariables = null;
                    m.tryCatchBlocks.clear();
                    if (log) {
                        m.instructions.add(new VarInsnNode(Opcodes.ALOAD, 1));
                        m.instructions.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "AutoResyncProbe", "capture", "(Ljava/lang/String;)V", false));
                    } else {
                        m.instructions.add(new VarInsnNode(Opcodes.ALOAD, 0));
                        for (int v = 1; v <= 3; v++) m.instructions.add(new VarInsnNode(Opcodes.ILOAD, v));
                        m.instructions.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "AutoResyncProbe", "recordSave", "(Ljava/lang/Object;ZZZ)V", false));
                    }
                    m.instructions.add(new InsnNode(Opcodes.RETURN));
                }
                var writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
                node.accept(writer);
                return writer.toByteArray();
            }
        });
    }

    public static void capture(String message) {
        messages.add(message);
        if (failBeforeSave) throw new IllegalStateException("fixture: log failure");
    }

    public static void recordSave(Object engine, boolean debug, boolean debugOnly, boolean reloadHost) throws Exception {
        check(!debugOnly && reloadHost, "native sync must call the full snapshot with host reload");
        sends++;
        if (failDuringSave) throw new IllegalStateException("fixture: snapshot failure");
        Field counter = field(engine.getClass(), "ar");
        counter.setInt(engine, counter.getInt(engine) + 1);
    }

    @SuppressWarnings("unchecked")
    public static void main(String[] args) throws Exception {
        Class.forName("android.os.Looper").getMethod("a").invoke(null);
        Object context = Class.forName("android.content.ServerContext").getConstructor().newInstance();
        Object game = type("game.i").getConstructor(Class.forName("android.content.Context")).newInstance(context);
        Class<?> netType = type("gameFramework.j.ad");
        Object net = netType.getConstructor().newInstance();
        field(type("gameFramework.l"), "bX").set(game, net);
        for (String name : new String[]{ "B", "C", "aW" }) field(netType, name).setBoolean(net, true);
        Class<?> helper = type("gameFramework.j.HessAutoResyncTest");
        Object test = helper.getField("INSTANCE").get(null);
        var forceOnce = helper.getMethod("forceOnce", netType);
        Field age = field(netType, "bo");
        Field attempts = field(netType, "bp");
        age.setFloat(net, 7f);
        attempts.setInt(net, 6);
        System.clearProperty(PROPERTY);
        check(error(forceOnce.invoke(test, net)).equals("test_auto_resync_disabled"), "disabled property was not enforced");
        System.setProperty(PROPERTY, "true");
        check(error(forceOnce.invoke(test, net)).equals("test_auto_resync_no_player"), "missing participant was not rejected");
        check(messages.isEmpty() && sends == 0, "disabled requests touched the native check");

        Class<?> peerType = type("gameFramework.j.c");
        Object peer = peerType.getConstructor(netType, java.net.Socket.class).newInstance(net, null);
        field(peerType, "p").setBoolean(peer, true);
        Object team = type("game.e").getConstructor(int.class, boolean.class, String.class).newInstance(0, true, "TestPlayer");
        field(peerType, "z").set(peer, team);
        ((Collection<Object>) field(netType, "aM").get(net)).add(peer);
        Field desync = field(peerType, "v");
        Field disabled = field(netType, "as");
        disabled.setBoolean(null, true);
        check(error(forceOnce.invoke(test, net)).equals("test_auto_resync_engine_full_sync_disabled"), "native full sync switch was ignored");
        disabled.setBoolean(null, false);

        failBeforeSave = true;
        checkFailure(() -> forceOnce.invoke(test, net), "fixture: log failure");
        check(!desync.getBoolean(peer) && attempts.getInt(net) == 6 && age.getFloat(net) == 7f && sends == 0,
                "an abort before the save did not restore the synthetic state");
        failBeforeSave = false;
        messages.clear();

        check(forceOnce.invoke(test, net) == null, "native check did not complete");
        check(messages.size() == 1 && messages.get(0).startsWith("Resyncing game for") && messages.get(0).contains("TestPlayer"),
                "expected the native text with the active participant: " + messages);
        check(sends == 1 && attempts.getInt(net) == 6 && age.getFloat(net) == 0f && !desync.getBoolean(peer),
                "one-shot state or native cleanup is incorrect");
        System.out.println("Native message: " + messages.get(0));

        failDuringSave = true;
        checkFailure(() -> forceOnce.invoke(test, net), "fixture: snapshot failure");
        check(sends == 2 && attempts.getInt(net) == 6 && age.getFloat(net) == 0f && !desync.getBoolean(peer),
                "failed save left an artificial mismatch or modified the backoff");
        System.out.println("Native full branch called once per request; disabled, empty-room and rollback checks passed.");
    }

    private interface Invocation { Object run() throws Exception; }
    private static void checkFailure(Invocation invoke, String expected) throws Exception {
        try { invoke.run(); } catch (InvocationTargetException failure) {
            check(expected.equals(failure.getCause().getMessage()), "unexpected failure: " + failure.getCause());
            return;
        }
        throw new AssertionError("missing fixture exception");
    }
    private static String error(Object result) { return result == null ? "<success>" : ((Throwable) result).getMessage(); }
    private static Class<?> type(String name) throws ClassNotFoundException {
        return Class.forName(ROOT + name, false, AutoResyncProbe.class.getClassLoader());
    }
    private static Field field(Class<?> type, String name) throws Exception {
        Field f = type.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }
    private static void check(boolean value, String message) { if (!value) throw new AssertionError(message); }
}
