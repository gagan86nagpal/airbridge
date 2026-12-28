package app.airbridge.v8;

import android.app.*;
import android.content.*;
import android.net.*;
import android.net.wifi.*;
import android.os.*;
import android.provider.*;
import java.io.*;
import java.net.*;
import java.util.*;

public class Host extends Service {
  static volatile Host active;
  static volatile String issue = "";
  volatile Room room;
  volatile String status = "Starting…", ssid = "", password = "", security = "WPA";
  volatile boolean ended, automatic;
  WifiManager.LocalOnlyHotspotReservation lease;
  PowerManager.WakeLock wake;
  Handler handler = new Handler(Looper.getMainLooper());
  String chosen;

  public IBinder onBind(Intent i) {
    return null;
  }

  public static Map<String, String> interfaces() {
    Map<String, String> ips = new LinkedHashMap<>();
    try {
      for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces())) {
        String name = n.getName();
        if (!n.isUp()
            || !(name.startsWith("wlan")
                || name.startsWith("ap")
                || name.startsWith("softap")
                || name.startsWith("swlan")
                || name.startsWith("wifi")
                || name.startsWith("bridge")
                || name.startsWith("br_"))) continue;
        for (InetAddress a : Collections.list(n.getInetAddresses()))
          if (a instanceof Inet4Address && a.isSiteLocalAddress())
            ips.put(name, a.getHostAddress());
      }
    } catch (Exception ignored) {
    }
    return ips;
  }

  public int onStartCommand(Intent it, int flags, int start) {
    if (it == null || "stop".equals(it.getAction())) {
      stopSelf();
      return START_NOT_STICKY;
    }
    if (active != null) return START_NOT_STICKY;
    active = this;
    issue = "";
    NotificationManager nm = getSystemService(NotificationManager.class);
    nm.createNotificationChannel(
        new NotificationChannel("room", "Sharing session", NotificationManager.IMPORTANCE_LOW));
    PendingIntent open =
        PendingIntent.getActivity(
            this, 0, new Intent(this, Main.class), PendingIntent.FLAG_IMMUTABLE);
    PendingIntent stop =
        PendingIntent.getService(
            this, 1, new Intent(this, Host.class).setAction("stop"), PendingIntent.FLAG_IMMUTABLE);
    startForeground(
        1,
        new Notification.Builder(this, "room")
            .setSmallIcon(R.drawable.icon)
            .setContentTitle("AirBridge · Sharing on")
            .setContentText("Tap to see the room and files")
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(
                new Notification.Action.Builder(android.R.drawable.ic_delete, "Stop", stop).build())
            .build());
    wake =
        getSystemService(PowerManager.class)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AirBridge:room");
    wake.acquire(7200000);
    handler.postDelayed(() -> fail("Room expired after two hours."), 7200000);
    chosen = it.getStringExtra("ip");
    automatic = chosen == null;
    if (!automatic) {
      ssid = it.getStringExtra("ssid");
      password = it.getStringExtra("password");
      startRoom(chosen);
      return START_NOT_STICKY;
    }
    status = "Creating a private Wi-Fi network…";
    Map<String, String> before = interfaces();
    try {
      getSystemService(WifiManager.class)
          .startLocalOnlyHotspot(
              new WifiManager.LocalOnlyHotspotCallback() {
                public void onStarted(WifiManager.LocalOnlyHotspotReservation r) {
                  if (ended) {
                    r.close();
                    return;
                  }
                  lease = r;
                  SoftApConfiguration c = r.getSoftApConfiguration();
                  ssid = c.getSsid();
                  password = c.getPassphrase();
                  if (ssid == null || password == null) {
                    fail("Could not read Wi-Fi credentials. Try existing Wi-Fi.");
                    return;
                  }
                  if (c.getSecurityType() == SoftApConfiguration.SECURITY_TYPE_WPA3_SAE)
                    security = "SAE";
                  find(before, 0);
                }

                public void onFailed(int reason) {
                  fail(
                      "Android could not create a hotspot ("
                          + reason
                          + "). Turn off Personal Hotspot, enable Wi-Fi and Location, or use"
                          + " existing Wi-Fi.");
                }

                public void onStopped() {
                  if (!ended) fail("Hotspot stopped by Android.");
                }
              },
              handler);
    } catch (Exception e) {
      fail("Allow nearby devices, enable Location and try again. Or use existing Wi-Fi.");
    }
    return START_NOT_STICKY;
  }

  void find(Map<String, String> before, int tries) {
    if (ended) return;
    for (Map.Entry<String, String> e : interfaces().entrySet())
      if (!e.getValue().equals(before.get(e.getKey()))) {
        startRoom(e.getValue());
        return;
      }
    if (tries < 25) handler.postDelayed(() -> find(before, tries + 1), 500);
    else fail("No hotspot address found. Try the phone’s regular hotspot with existing Wi-Fi.");
  }

  void fail(String s) {
    if (!ended) {
      issue = s;
      stopSelf();
    }
  }

  void watch(String ip) {
    if (ended) return;
    if (!interfaces().containsValue(ip)) {
      fail("Network changed. Start a new room.");
      return;
    }
    handler.postDelayed(() -> watch(ip), 5000);
  }

  static synchronized String log(Context c) {
    return c.getSharedPreferences("activity", MODE_PRIVATE).getString("recent", "[]");
  }

  static synchronized void saveLog(Context c, org.json.JSONObject row) {
    try {
      org.json.JSONArray next = new org.json.JSONArray();
      if (row != null) {
        next.put(row);
        org.json.JSONArray prev = new org.json.JSONArray(log(c));
        for (int n = 0; n < Math.min(99, prev.length()); n++) next.put(prev.get(n));
      }
      c.getSharedPreferences("activity", MODE_PRIVATE)
          .edit()
          .putString("recent", next.toString())
          .apply();
    } catch (Exception ignored) {
    }
  }

  void startRoom(String ip) {
    status = "Preparing room…";
    new Thread(
            () -> {
              try {
                ByteArrayOutputStream b = new ByteArrayOutputStream();
                try (InputStream f = getAssets().open("index.html")) {
                  byte[] chunk = new byte[8192];
                  int n;
                  while ((n = f.read(chunk)) != -1) b.write(chunk, 0, n);
                }
                Room r = new Room(ip, 8080, b.toByteArray());
                r.recorder = row -> saveLog(this, row);
                synchronized (this) {
                  if (ended) {
                    r.close();
                    return;
                  }
                  room = r;
                }
                handler.post(() -> watch(ip));
              } catch (Exception e) {
                fail("Could not listen on " + ip + ":8080. Check Wi-Fi and retry.");
              }
            })
        .start();
  }

  public synchronized void onDestroy() {
    ended = true;
    active = null;
    handler.removeCallbacksAndMessages(null);
    if (lease != null) lease.close();
    if (wake != null && wake.isHeld()) wake.release();
    if (room != null) new Thread(room::close).start();
    super.onDestroy();
  }
}
