import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.channels.Selector;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.util.concurrent.TimeUnit;
import java.util.Set;
import java.util.Iterator;

public class Probe {
  public static void main(String[] a) throws Exception {
    System.out.println("selector impl = " + java.nio.channels.spi.SelectorProvider.provider().getClass().getName());
    System.out.println("  prop jdk.enableWEPoll=" + System.getProperty("jdk.enableWEPoll"));
    System.out.println("  prop java.nio.useWindowsPipeSelector=" + System.getProperty("java.nio.useWindowsPipeSelector"));

    // 1) plain blocking loopback
    try {
      ServerSocket s = new ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"));
      int port = s.getLocalPort();
      Socket c = new Socket("127.0.0.1", port);
      System.out.println("[blocking] OK port=" + port);
      c.close(); s.close();
    } catch (Exception e) {
      System.out.println("[blocking] FAIL " + e);
    }

    // 2) nio selector + server + client loopback (what the Gradle daemon does)
    try (Selector sel = Selector.open()) {
      System.out.println("nio selector class = " + sel.getClass().getName());
      try (ServerSocketChannel srv = ServerSocketChannel.open().bind(new InetSocketAddress("127.0.0.1", 0))) {
        srv.configureBlocking(false);
        srv.register(sel, java.nio.channels.SelectionKey.OP_ACCEPT);
        InetSocketAddress bound = (InetSocketAddress) srv.getLocalAddress();
        System.out.println("nio server bound to port=" + bound.getPort());
        boolean accepted = false;
        long deadline = System.currentTimeMillis() + 3000;
        try (SocketChannel cli = SocketChannel.open(new InetSocketAddress("127.0.0.1", bound.getPort()))) {
          while (System.currentTimeMillis() < deadline) {
            if (sel.select(200) > 0) {
              Iterator<java.nio.channels.SelectionKey> it = sel.selectedKeys().iterator();
              while (it.hasNext()) {
                java.nio.channels.SelectionKey k = it.next();
                it.remove();
                if (k.isAcceptable()) {
                  srv.accept();
                  accepted = true;
                }
              }
            }
            if (accepted) break;
          }
          System.out.println("[nio] " + (accepted ? "OK (loopback accept works)" : "FAIL (no accept within 3s)"));
        }
      }
    } catch (Exception e) {
      System.out.println("[nio] OPEN/USE FAIL " + e);
      for (StackTraceElement st : e.getStackTrace()) if (st.getClassName().contains("nio")) System.out.println("    " + st);
    }
  }
}
