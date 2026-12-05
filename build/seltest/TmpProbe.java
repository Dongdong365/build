public class TmpProbe {
  public static void main(String[] a) {
    System.out.println("java.io.tmpdir        = " + System.getProperty("java.io.tmpdir"));
    System.out.println("env TEMP              = " + System.getenv("TEMP"));
    System.out.println("env TMP               = " + System.getenv("TMP"));
    System.out.println("env USERPROFILE       = " + System.getenv("USERPROFILE"));
    java.io.File f = new java.io.File(System.getProperty("java.io.tmpdir"));
    System.out.println("tmpdir exists          = " + f.exists());
    System.out.println("tmpdir writable        = " + f.canWrite());
    // actually try to make a file
    try (java.io.FileOutputStream o = new java.io.FileOutputStream(f, null)) {
      o.close();
      System.out.println("can write to tmpdir    = true");
    } catch (Exception e) {
      System.out.println("can write to tmpdir    = false (" + e + ")");
    }
  }
}
