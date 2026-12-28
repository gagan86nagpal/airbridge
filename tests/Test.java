package app.airbridge.v8;

import java.io.*;
import java.nio.file.*;

class Test {
  public static void main(String[] a) throws Exception {
    Room r =
        new Room(
            "127.0.0.1",
            a.length > 1 ? Integer.parseInt(a[1]) : 18891,
            Files.readAllBytes(Paths.get(a.length > 0 ? a[0] : "assets/index.html")));
    System.out.println(r.pin + " " + r.secret);
    System.in.read();
    r.close();
  }
}
