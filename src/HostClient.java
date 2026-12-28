package app.airbridge.v8;

import android.app.*;
import android.content.*;
import android.graphics.Color;
import android.net.Uri;
import android.os.*;
import android.provider.*;
import android.util.Base64;
import android.view.*;
import android.webkit.*;
import android.widget.*;
import java.io.*;
import java.util.*;
import org.json.*;

/** Privileged bindings exist only in the bundled, offline host page. */
final class HostClient {
  final Main a;
  final Host host;
  final Room room;
  final WebView web;
  final String uid = Room.key();
  volatile boolean disposed;
  ValueCallback<Uri[]> picker;
  final Map<String, Pending> pending = new HashMap<>();
  final Map<String, Uri> completed = new HashMap<>();
  static final String ROOM_PAGE = "https://appassets.androidplatform.net/airbridge/index.html";
  static final String HOST_POLICY =
      "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; img-src blob:;"
          + " media-src blob:; frame-src 'none'; object-src 'none'; base-uri 'none'; form-action"
          + " 'none'";
  private boolean loadFailed;

  private boolean isRoomPage(WebResourceRequest request) {
    return request.isForMainFrame()
        && "GET".equals(request.getMethod())
        && ROOM_PAGE.equals(request.getUrl().toString());
  }

  void retryIfFailed() {
    if (loadFailed && valid()) {
      loadFailed = false;
      web.loadUrl(ROOM_PAGE);
    }
  }

  static class Pending {
    long size, got;
    Uri uri;
    OutputStream out;
  }

  HostClient(Main main, Host service) {
    a = main;
    host = service;
    room = host.room;
    web = new WebView(a);
    web.setBackgroundColor(Color.rgb(245, 245, 247));
    WebSettings s = web.getSettings();
    s.setJavaScriptEnabled(true);
    s.setAllowFileAccess(false);
    s.setAllowContentAccess(false);
    s.setDomStorageEnabled(false);
    s.setJavaScriptCanOpenWindowsAutomatically(false);
    s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
    s.setCacheMode(WebSettings.LOAD_NO_CACHE);
    web.setWebViewClient(
        new WebViewClient() {
          public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest req) {
            return !isRoomPage(req);
          }

          @Override
          public void onReceivedError(WebView v, WebResourceRequest req, WebResourceError err) {
            if (req.isForMainFrame()) loadFailed = true;
          }

          @Override
          public void onReceivedHttpError(
              WebView v, WebResourceRequest req, WebResourceResponse response) {
            if (req.isForMainFrame()) loadFailed = true;
          }

          @Override
          public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest req) {
            // Serve the APK asset locally. No DNS, network server or data: navigation.
            if (isRoomPage(req) && !disposed) {
              Map<String, String> headers = new HashMap<>();
              headers.put("Content-Security-Policy", HOST_POLICY);
              headers.put("Cache-Control", "no-store");
              headers.put("X-Content-Type-Options", "nosniff");
              return new WebResourceResponse(
                  "text/html", "UTF-8", 200, "OK", headers, new ByteArrayInputStream(room.page));
            }
            return new WebResourceResponse(
                "text/plain",
                "UTF-8",
                403,
                "Forbidden",
                Collections.emptyMap(),
                new ByteArrayInputStream(new byte[0]));
          }

          public boolean onRenderProcessGone(WebView v, RenderProcessGoneDetail info) {
            if (a.client == HostClient.this) {
              a.stopClient();
              a.phase = "";
              a.render();
            }
            return true;
          }
        });
    web.setWebChromeClient(
        new WebChromeClient() {
          public boolean onShowFileChooser(
              WebView v, ValueCallback<Uri[]> cb, FileChooserParams params) {
            if (picker != null) picker.onReceiveValue(null);
            picker = cb;
            try {
              a.startActivityForResult(
                  new Intent(Intent.ACTION_OPEN_DOCUMENT)
                      .addCategory(Intent.CATEGORY_OPENABLE)
                      .setType("*/*")
                      .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                      .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                  91);
            } catch (Exception e) {
              cb.onReceiveValue(null);
              picker = null;
            }
            return true;
          }
        });
    room.users.put(uid, new Room.User("Android host", room.host.split(":")[0]));
    web.addJavascriptInterface(new Bridge(), "PixelNative");
    web.loadUrl(ROOM_PAGE);
  }

  void picked(int result, Intent data) {
    if (picker == null) return;
    List<Uri> list = new ArrayList<>();
    if (result == Activity.RESULT_OK && data != null) {
      ClipData cd = data.getClipData();
      if (cd != null) {
        for (int i = 0; i < cd.getItemCount(); i++) list.add(cd.getItemAt(i).getUri());
      } else if (data.getData() != null) list.add(data.getData());
    }
    list.removeIf(u -> u == null || !"content".equals(u.getScheme()));
    ValueCallback<Uri[]> cb = picker;
    picker = null;
    cb.onReceiveValue(list.isEmpty() ? null : list.toArray(new Uri[0]));
  }

  void destroy() {
    disposed = true;
    if (picker != null) picker.onReceiveValue(null);
    picker = null;
    room.leave(uid);
    web.removeJavascriptInterface("PixelNative");
    web.destroy();
    new Thread(
            () -> {
              synchronized (pending) {
                for (Pending p : pending.values()) discard(p);
                pending.clear();
              }
            })
        .start();
  }

  void discard(Pending p) {
    if (p == null) return;
    try {
      if (p.out != null) p.out.close();
    } catch (Exception ignored) {
    }
    try {
      if (p.uri != null) a.getContentResolver().delete(p.uri, null, null);
    } catch (Exception ignored) {
    }
  }

  static String mime(String name) {
    String ext = name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
    String t = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
    return t == null ? "application/octet-stream" : t;
  }

  boolean valid() {
    return !disposed && !room.closed && Host.active == host;
  }

  public final class Bridge {
    @JavascriptInterface
    public String call(String path, String body) {
      try {
        if (!valid()) throw new IOException();
        Room.User user = room.users.get(uid);
        if (user == null) throw new IOException();
        user.last = Room.now();
        if (path.equals("state")) {
          synchronized (room) {
            return room.state(uid)
                .put("activity", room.activity(true))
                .put("broadcast", room.broadcast)
                .toString();
          }
        }
        if (path.equals("act")) return room.act(uid, new JSONObject(body));
      } catch (Exception ignored) {
      }
      return "!Request expired or not permitted";
    }

    @JavascriptInterface
    public void control(String op) {
      a.runOnUiThread(
          () -> {
            if (!valid()) return;
            switch (op) {
              case "shareApp":
                a.shareApp();
                break;
              case "wifi":
                a.qr(true, host);
                break;
              case "room":
                a.qr(false, host);
                break;
              case "history":
                a.history();
                break;
              case "on":
                room.broadcast(true);
                break;
              case "off":
                room.broadcast(false);
                break;
              case "end":
                new AlertDialog.Builder(a)
                    .setTitle("End room for everyone?")
                    .setMessage("Active transfers will stop.")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton(
                        "End room", (d, w) -> a.stopService(new Intent(a, Host.class)))
                    .show();
                break;
            }
          });
    }

    @JavascriptInterface
    public String details() {
      try {
        return new JSONObject()
            .put("url", "http://" + room.host)
            .put("pin", room.pin)
            .put("ssid", host.ssid)
            .toString();
      } catch (Exception e) {
        return "{}";
      }
    }

    @JavascriptInterface
    public String begin(String tid) {
      synchronized (pending) {
        Pending p = new Pending();
        try {
          if (!valid() || pending.containsKey(tid)) return "Room unavailable";
          String name;
          synchronized (room) {
            Room.Transfer t = room.transfers.get(tid);
            if (t == null || !uid.equals(t.receiver) || !t.phase.equals("live"))
              return "Request expired";
            Room.Share f = room.shares.get(t.file);
            if (f == null) return "No longer shared";
            p.size = f.size;
            name = Room.safe(f.name);
          }
          if (Environment.getExternalStorageDirectory().getUsableSpace() < p.size + 128000000)
            return "Not enough free space on this phone";
          ContentValues v = new ContentValues();
          v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
          v.put(MediaStore.MediaColumns.MIME_TYPE, mime(name));
          v.put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/AirBridge/");
          v.put(MediaStore.MediaColumns.IS_PENDING, 1);
          ContentResolver cr = a.getContentResolver();
          p.uri = Objects.requireNonNull(cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v));
          p.out = Objects.requireNonNull(cr.openOutputStream(p.uri, "w"));
          pending.put(tid, p);
          return "";
        } catch (Exception e) {
          discard(p);
          return "Could not create download";
        }
      }
    }

    @JavascriptInterface
    public String write(String tid, String b64) {
      synchronized (pending) {
        Pending p = pending.get(tid);
        try {
          if (!valid() || p == null || b64.length() > 400000) return "Transfer stopped";
          byte[] b = Base64.decode(b64, Base64.NO_WRAP);
          if (p.got + b.length > p.size) throw new IOException();
          p.out.write(b);
          p.got += b.length;
          return "";
        } catch (Exception e) {
          discard(pending.remove(tid));
          return "Could not write file";
        }
      }
    }

    @JavascriptInterface
    public String finish(String tid) {
      synchronized (pending) {
        Pending p = pending.remove(tid);
        try {
          if (!valid() || p == null || p.got != p.size) throw new IOException();
          p.out.close();
          ContentValues v = new ContentValues();
          v.put(MediaStore.MediaColumns.IS_PENDING, 0);
          if (a.getContentResolver().update(p.uri, v, null, null) != 1) throw new IOException();
          completed.put(tid, p.uri);
          return "";
        } catch (Exception e) {
          discard(p);
          return "Could not finish saving";
        }
      }
    }

    @JavascriptInterface
    public void abort(String tid) {
      synchronized (pending) {
        discard(pending.remove(tid));
      }
    }

    @JavascriptInterface
    public void open(String tid) {
      synchronized (pending) {
        Uri u = completed.get(tid);
        if (u != null)
          a.runOnUiThread(
              () -> {
                try {
                  a.startActivity(
                      new Intent(Intent.ACTION_VIEW)
                          .setDataAndType(u, a.getContentResolver().getType(u))
                          .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
                } catch (Exception e) {
                  Toast.makeText(a, "Open from Downloads/AirBridge", Toast.LENGTH_LONG).show();
                }
              });
      }
    }
  }
}
