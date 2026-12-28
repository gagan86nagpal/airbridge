package app.airbridge.v8;

import java.util.*;
import org.json.*;

class HistoryTest extends DirectTest {
  public static void main(String[] args) throws Exception {
    try (Room r = new Room("127.0.0.1", 18894, new byte[0])) {
      ArrayList<JSONObject> entries = new ArrayList<>();
      r.recorder = entries::add;
      for (String uid : new String[] {"mac1", "ios1", "oth1"})
        r.users.put(uid, new Room.User(uid, "127.0.0.1"));
      String f =
          r.act(
              "mac1", new JSONObject().put("op", "share").put("name", "foo.mov").put("size", 100));
      String t = call(r, "ios1", "request", f);
      call(r, "mac1", "allow", t);
      call(r, "mac1", "offer", t);
      call(r, "ios1", "answer", t);
      call(r, "ios1", "done", t);
      assert r.state().getJSONArray("activity").length() == 0;
      assert r.state("oth1").getJSONArray("history").length() == 0;
      r.broadcast(true);
      assert r.state("oth1").getJSONArray("history").length() == 0;
      String t2 = call(r, "ios1", "request", f);
      call(r, "mac1", "deny", t2);
      assert r.state("oth1").getJSONArray("history").length() == 1;
      r.broadcast(false);
      assert r.state("oth1").getJSONArray("history").length() == 0;
      call(r, "ios1", "request", f);
      r.leave("mac1");
      assert entries.size() == 3;
      assert r.state("ios1").getJSONArray("history").length() == 3;
      assert entries.get(0).getString("from").startsWith("mac1");
      assert !entries.toString().contains("dummy");
      System.out.println("Done / declined / cancelled history retained without SDP, privacy OK");
    }
  }
}
