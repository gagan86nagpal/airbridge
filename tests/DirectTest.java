package app.airbridge.v8;

import java.io.*;
import org.json.*;

class DirectTest {
  static String call(Room r, String id, String op, String ref) throws Exception {
    return r.act(id, new JSONObject().put("op", op).put("id", ref).put("sdp", "dummy"));
  }

  static void denied(Room r, String id, String op, String ref) throws Exception {
    try {
      call(r, id, op, ref);
      throw new AssertionError();
    } catch (IOException ok) {
    }
  }

  public static void main(String[] a) throws Exception {
    try (Room r = new Room("127.0.0.1", 18894, new byte[0])) {
      for (String id : new String[] {"mac1", "ios1", "oth1"})
        r.users.put(id, new Room.User(id, "127.0.0.1"));
      JSONObject meta =
          new JSONObject().put("op", "share").put("size", 50000000000L).put("name", "limit.mov");
      String f = r.act("mac1", meta);
      assert r.shares.get(f).size == 50000000000L;
      try {
        r.act("mac1", meta.put("size", 50000000001L));
        throw new AssertionError();
      } catch (IOException ok) {
      }
      String t = call(r, "ios1", "request", f);
      assert r.transfers.get(t).phase.equals("ask");
      denied(r, "ios1", "allow", t);
      denied(r, "mac1", "offer", t);
      denied(r, "oth1", "remove", f);
      call(r, "mac1", "allow", t);
      call(r, "mac1", "offer", t);
      denied(r, "oth1", "answer", t);
      assert r.state("oth1").getJSONArray("events").length() == 0;
      call(r, "ios1", "answer", t);
      call(r, "ios1", "done", t);
      String next = call(r, "ios1", "request", f);
      assert !next.equals(t) && r.transfers.get(next).phase.equals("ask");
      System.out.println(
          "50 GB boundary, deny self-approval, deny third-party answer, single-use approval"
              + " verified");
    }
  }
}
