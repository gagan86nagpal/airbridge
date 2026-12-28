package app.airbridge.v8;

import android.app.*;
import android.content.*;
import android.content.pm.*;
import android.graphics.*;
import android.graphics.drawable.*;
import android.os.*;
import android.text.*;
import android.view.*;
import android.widget.*;
import com.google.zxing.*;
import com.google.zxing.common.*;
import java.util.*;
import org.json.*;

public class Main extends Activity {
  private static final String APP_LINK = "https://github.com/gagan86nagpal/airbridge";
  final int bg = 0xfff2f2f7,
      ink = 0xff101014,
      gray = 0xff62626b,
      green = 0xffa5d3ff,
      white = Color.WHITE;
  Handler h = new Handler(Looper.getMainLooper());
  ScrollView scroll;
  LinearLayout root, devices, uploads, activity;
  TextView transferHeader;
  boolean expanded = true;
  int previousActive = 0;
  String phase = "", snapshot = "";
  Room seen;
  boolean waiting;

  int dp(int x) {
    return Math.round(x * getResources().getDisplayMetrics().density);
  }

  void style(View v, int color, int radius) {
    GradientDrawable d = new GradientDrawable();
    d.setColor(color);
    d.setCornerRadius(dp(radius));
    v.setBackground(d);
  }

  LinearLayout box(LinearLayout parent, int color) {
    LinearLayout l = new LinearLayout(this);
    l.setOrientation(LinearLayout.VERTICAL);
    l.setPadding(dp(17), dp(15), dp(17), dp(15));
    style(l, color, 20);
    LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
    p.topMargin = dp(14);
    parent.addView(l, p);
    return l;
  }

  TextView text(LinearLayout l, String s, int size, int color, boolean bold) {
    TextView t = new TextView(this);
    t.setText(s);
    t.setTextSize(size);
    t.setTextColor(color);
    t.setPadding(0, dp(4), 0, dp(4));
    if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
    l.addView(t, new LinearLayout.LayoutParams(-1, -2));
    return t;
  }

  TextView button(LinearLayout l, String s, int color, View.OnClickListener click) {
    TextView t = text(l, s, 16, color == ink ? white : ink, true);
    style(t, color, 15);
    t.setGravity(Gravity.CENTER);
    t.setPadding(dp(8), dp(15), dp(8), dp(15));
    ((LinearLayout.LayoutParams) t.getLayoutParams()).topMargin = dp(10);
    t.setOnClickListener(click);
    return t;
  }

  public void onCreate(Bundle b) {
    super.onCreate(b);
    getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
    scroll = new ScrollView(this);
    scroll.setBackgroundColor(bg);
    root = new LinearLayout(this);
    root.setOrientation(LinearLayout.VERTICAL);
    scroll.addView(root);
    setContentView(scroll);
    scroll.setOnApplyWindowInsetsListener(
        (v, i) -> {
          Insets z =
              i.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
          v.setPadding(z.left, z.top, z.right, z.bottom);
          return i;
        });
    root.setPadding(dp(20), dp(12), dp(20), dp(32));
  }

  final Runnable tick =
      new Runnable() {
        public void run() {
          render();
          h.postDelayed(this, 700);
        }
      };

  protected void onResume() {
    super.onResume();
    if (client != null) client.retryIfFailed();
    tick.run();
  }

  protected void onPause() {
    h.removeCallbacks(tick);
    super.onPause();
  }

  void start() {
    if (checkSelfPermission("android.permission.NEARBY_WIFI_DEVICES")
        != PackageManager.PERMISSION_GRANTED) {
      requestPermissions(
          new String[] {
            "android.permission.NEARBY_WIFI_DEVICES", "android.permission.POST_NOTIFICATIONS"
          },
          40);
      return;
    }
    startForegroundService(new Intent(this, Host.class));
  }

  public void onRequestPermissionsResult(int r, String[] p, int[] g) {
    super.onRequestPermissionsResult(r, p, g);
    if (r == 40 && g.length > 0 && g[0] == 0) start();
    else
      Toast.makeText(this, "Allow Nearby devices or choose an existing network.", Toast.LENGTH_LONG)
          .show();
  }

  void existing() {
    Map<String, String> ips = Host.interfaces();
    if (ips.isEmpty()) {
      new AlertDialog.Builder(this)
          .setMessage("Turn on your phone hotspot or join a Wi-Fi network first.")
          .setPositiveButton("OK", null)
          .show();
      return;
    }
    LinearLayout l = new LinearLayout(this);
    l.setOrientation(LinearLayout.VERTICAL);
    l.setPadding(dp(22), 0, dp(22), 0);
    text(
        l,
        "Pick the interface your guests use. Enter its exact network name and password to generate"
            + " the Wi-Fi QR, or leave both blank for manual joining.",
        14,
        gray,
        false);
    Spinner selector = new Spinner(this);
    ArrayList<String> choices = new ArrayList<>();
    for (String k : ips.keySet()) choices.add(k + "    " + ips.get(k));
    selector.setAdapter(
        new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, choices));
    l.addView(selector);
    EditText n = new EditText(this), p = new EditText(this);
    n.setHint("Wi-Fi name (optional)");
    p.setHint("WPA2 password (optional)");
    n.setSingleLine();
    p.setSingleLine();
    p.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
    l.addView(n);
    l.addView(p);
    new AlertDialog.Builder(this)
        .setTitle("Existing Wi-Fi or hotspot")
        .setView(l)
        .setNegativeButton("Cancel", null)
        .setPositiveButton(
            "Start sharing",
            (d, w) -> {
              String ip = new ArrayList<>(ips.values()).get(selector.getSelectedItemPosition());
              startForegroundService(
                  new Intent(this, Host.class)
                      .putExtra("ip", ip)
                      .putExtra("ssid", n.getText().toString())
                      .putExtra("password", p.getText().toString()));
            })
        .show();
  }

  String escape(String v) {
    return v.replace("\\", "\\\\")
        .replace(";", "\\;")
        .replace(",", "\\,")
        .replace(":", "\\:")
        .replace("\"", "\\\"");
  }

  void qr(boolean first, Host host) {
    Room r = host.room;
    LinearLayout l = new LinearLayout(this);
    l.setOrientation(LinearLayout.VERTICAL);
    l.setPadding(dp(22), 0, dp(22), 0);
    String url = "http://" + r.host + "/";
    String data =
        first
            ? "WIFI:T:"
                + host.security
                + ";S:"
                + escape(host.ssid)
                + ";P:"
                + escape(host.password)
                + ";;"
            : url + "#" + r.secret;
    if (!first || !host.ssid.isEmpty() && !host.password.isEmpty()) {
      try {
        BitMatrix m =
            new com.google.zxing.qrcode.QRCodeWriter()
                .encode(
                    data,
                    BarcodeFormat.QR_CODE,
                    720,
                    720,
                    Collections.singletonMap(EncodeHintType.CHARACTER_SET, "UTF-8"));
        Bitmap b = Bitmap.createBitmap(720, 720, Bitmap.Config.RGB_565);
        int[] row = new int[720];
        for (int y = 0; y < 720; y++) {
          for (int x = 0; x < 720; x++) row[x] = m.get(x, y) ? Color.BLACK : white;
          b.setPixels(row, 0, 720, 0, y, 720, 1);
        }
        ImageView iv = new ImageView(this);
        iv.setImageBitmap(b);
        iv.setAdjustViewBounds(true);
        l.addView(iv, new LinearLayout.LayoutParams(-1, -2));
      } catch (Exception e) {
        text(l, "Use the manual details below.", 14, gray, false);
      }
    }
    text(l, first ? (host.ssid.isEmpty() ? "Join the same Wi-Fi" : host.ssid) : url, 19, ink, true)
        .setTextIsSelectable(true);
    text(
            l,
            first
                ? (host.password.isEmpty()
                    ? "Use your network’s password."
                    : "Wi-Fi password: " + host.password)
                : "Room code: " + r.pin,
            17,
            ink,
            true)
        .setTextIsSelectable(true);
    text(
        l,
        first
            ? "Stay connected even if there’s no internet."
            : "On a Mac, type the URL in the address bar, then enter the room code.",
        14,
        gray,
        false);
    AlertDialog dialog =
        new AlertDialog.Builder(this)
            .setTitle(first ? "1   Join Wi-Fi" : "2   Open AirBridge")
            .setView(l)
            .setPositiveButton(
                first ? "Next QR" : "Done",
                (d, w) -> {
                  if (first && Host.active == host) qr(false, host);
                })
            .create();
    dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
    dialog.show();
  }

  void shareApp() {
    Intent share =
        new Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, "AirBridge for Android")
            .putExtra(Intent.EXTRA_TEXT, APP_LINK);
    startActivity(Intent.createChooser(share, "Share AirBridge"));
  }

  void history() {
    try {
      JSONArray rows = new JSONArray(Host.log(this));
      ScrollView sc = new ScrollView(this);
      LinearLayout l = new LinearLayout(this);
      l.setOrientation(LinearLayout.VERTICAL);
      l.setPadding(dp(24), dp(8), dp(24), dp(12));
      sc.addView(l);
      if (rows.length() == 0) text(l, "No transfers yet", 16, gray, false);
      for (int n = 0; n < rows.length(); n++) {
        JSONObject t = rows.getJSONObject(n);
        text(l, t.getString("name"), 16, ink, true);
        text(l, t.getString("from") + " → " + t.getString("to"), 14, gray, false);
        String state = t.getString("phase");
        text(
                l,
                (state.equals("done") ? "Received" : state)
                    + " · "
                    + android.text.format.Formatter.formatFileSize(this, t.getLong("size"))
                    + " · "
                    + new java.text.SimpleDateFormat("MMM d, HH:mm", Locale.getDefault())
                        .format(new Date(t.getLong("at"))),
                13,
                gray,
                false)
            .setPadding(0, 0, 0, dp(16));
      }
      new AlertDialog.Builder(this)
          .setTitle("Transfer history")
          .setView(sc)
          .setPositiveButton("Done", null)
          .setNegativeButton(
              "Clear history",
              (d, w) ->
                  new AlertDialog.Builder(this)
                      .setMessage("Clear this phone’s saved transfer log? Files are not affected.")
                      .setNegativeButton("Cancel", null)
                      .setPositiveButton("Clear", (x, y) -> Host.saveLog(this, null))
                      .show())
          .show();
    } catch (Exception ignored) {
    }
  }

  HostClient client;

  void stopClient() {
    if (client != null) {
      HostClient old = client;
      client = null;
      setContentView(scroll);
      old.destroy();
      getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }
  }

  protected void onActivityResult(int req, int res, Intent data) {
    super.onActivityResult(req, res, data);
    if (req == 91 && client != null) client.picked(res, data);
  }

  protected void onDestroy() {
    h.removeCallbacks(tick);
    if (client != null) {
      HostClient old = client;
      client = null;
      ((ViewGroup) old.web.getParent()).removeView(old.web);
      old.destroy();
    }
    super.onDestroy();
  }

  void render() {
    Host host = Host.active;
    Room r = host == null ? null : host.room;
    String next = host == null ? "off" + Host.issue : r == null ? host.status : r.host + r.pin;
    if (client != null && r != client.room) stopClient();
    if (r != null) {
      if (client == null) {
        client = new HostClient(this, host);
        FrameLayout frame = new FrameLayout(this);
        frame.setBackgroundColor(bg);
        frame.setOnApplyWindowInsetsListener(
            (v, i) -> {
              Insets z =
                  i.getInsets(
                      WindowInsets.Type.systemBars()
                          | WindowInsets.Type.displayCutout()
                          | WindowInsets.Type.ime());
              v.setPadding(z.left, z.top, z.right, z.bottom);
              return i;
            });
        frame.addView(client.web, new FrameLayout.LayoutParams(-1, -1));
        setContentView(frame);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        phase = "room";
      }
      return;
    }
    if (!phase.equals(next)) {
      phase = next;
      snapshot = "";
      root.removeAllViews();
      scroll.scrollTo(0, 0);
      text(root, "AirBridge", 30, ink, true);
      text(
          root,
          host == null ? "DIRECT TRANSFER" : "●   " + (r == null ? "STARTING" : "ROOM OPEN"),
          12,
          gray,
          true);
      if (host == null) {
        LinearLayout c = box(root, ink);
        text(c, "Scan or join Wi-Fi", 24, white, true);
        text(c, "One Wi-Fi network. Two QR codes.", 16, white, false);
        button(c, "Start sharing", green, v -> start());
        button(c, "Use existing Wi-Fi or hotspot", white, v -> existing());
        if (!Host.issue.isEmpty()) text(root, Host.issue, 15, 0xffa33e1e, true);
        LinearLayout z = box(root, white);
        text(z, "Devices", 19, ink, true);
        text(z, "Android   ·   This device", 16, ink, false);
        text(z, "Guests appear after joining the web room.", 14, gray, false);
        text(
            root,
            "Trusted networks only. Direct transfers, no relay. Room expires in 2 hours.",
            14,
            gray,
            false);
        button(root, "Share AirBridge", white, v -> shareApp());
        button(root, "Transfer history  ›", white, v -> history());
        text(root, "QR codes by ZXing · Apache License 2.0", 12, gray, false);
        return;
      }
      if (r == null) {
        text(root, host.status, 18, ink, true);
        button(root, "Cancel", white, v -> stopService(new Intent(this, Host.class)));
        return;
      }
    }
  }
}
