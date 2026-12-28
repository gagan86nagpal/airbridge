package app.airbridge.v8;

import java.io.*;
import org.json.*;

class ActivityTest extends DirectTest {
  public static void main(String[] a) throws Exception {
    try (Room r = new Room("127.0.0.1", 18894, new byte[0])) {
      for (String id : new String[] {"mac1", "ios1", "oth1"})
        r.users.put(id, new Room.User(id, "127.0.0.1"));
      String f =
          r.act(
              "mac1",
              new JSONObject()
                  .put("op", "share")
                  .put("size", 1000)
                  .put("name", "test")
                  .put("open", true));
      String t = call(r, "ios1", "request", f);
      call(r, "mac1", "offer", t);
      call(r, "ios1", "answer", t);
      JSONObject p = new JSONObject().put("op", "progress").put("id", t).put("bytes", 420);
      r.act("ios1", p);
      JSONObject activity = r.state().getJSONArray("activity").getJSONObject(0);
      assert activity.getLong("received") == 420
          && activity.getString("from").startsWith("mac1")
          && activity.getString("to").startsWith("ios1");
      assert !r.state("oth1").has("activity");
      r.broadcast(true);
      JSONObject guest = r.state("oth1");
      assert guest.getJSONArray("activity").length() == 1;
      assert guest.getJSONArray("events").length() == 0;
      assert !guest.toString().contains("dummy");
      r.broadcast(false);
      assert !r.state("oth1").has("activity");
      denied(r, "oth1", "progress", t);
      r.leave("ios1");
      assert r.transfers.isEmpty() && r.shares.size() == 1;
      denied(r, "ios1", "request", f);
      r.leave("mac1");
      assert r.shares.isEmpty() && r.users.size() == 1;
      System.out.println("Host-only transfer metadata, 42% progress, sender and receiver leave OK");
    }
  }
}
