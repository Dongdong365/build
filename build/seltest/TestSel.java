import java.nio.channels.Selector;
public class TestSel {
  public static void main(String[] a) throws Exception {
    System.out.println("prop java.nio.useWindowsPipeSelector=" +
        System.getProperty("java.nio.useWindowsPipeSelector"));
    for (int i = 0; i < 3; i++) {
      try (Selector s = Selector.open()) {
        System.out.println("selector ok: " + s.getClass().getName());
      }
    }
  }
}
