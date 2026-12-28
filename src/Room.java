package app.airbridge.v8;

import java.io.*;
import java.net.*;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;

class Room implements AutoCloseable {
  static class Share {
    String id = key(), name, owner;
    long size;
    boolean open;
  }

  static class Transfer {
    String id = key(), file, receiver, phase = "ask", offer = "", answer = "";
    long received = 0, changed = now();
    boolean visible, recorded;
  }

  final Map<String, Share> shares = new LinkedHashMap<>();
  final Map<String, Transfer> transfers = new LinkedHashMap<>();

  static class User {
    String name, ip;
    volatile long last = now();

    User(String n, String address) {
      name = n;
      ip = address;
    }
  }

  static long now() {
    return System.currentTimeMillis();
  }

  static String key() {
    return UUID.randomUUID().toString().replace("-", "");
  }

  final String pin = String.format(Locale.US, "%06d", new SecureRandom().nextInt(1000000)),
      secret = key();
  final ConcurrentMap<String, User> users = new ConcurrentHashMap<>();
  final ConcurrentMap<String, Deque<Long>> attempts = new ConcurrentHashMap<>();
  final Set<Socket> sockets = ConcurrentHashMap.newKeySet();
  final ExecutorService workers = Executors.newFixedThreadPool(20);
  final ServerSocket listener;
  final String host;
  final byte[] page;
  volatile boolean closed;

  Room(String ip, int port, byte[] page) throws Exception {
    this.page = page;
    host = ip + ":" + port;
    listener = new ServerSocket();
    listener.setReuseAddress(true);
    listener.bind(new InetSocketAddress(ip, port));
    listener.setSoTimeout(3000);
    new Thread(this::accept).start();
  }

  void accept() {
    long tick = 0;
    while (!closed) {
      try {
        if (now() - tick > 5000) {
          tick = now();
          clean();
          users.entrySet().removeIf(e -> now() - e.getValue().last > 3600000);
        }
        Socket s = listener.accept();
        if (sockets.size() >= 19) {
          s.close();
          continue;
        }
        sockets.add(s);
        workers.execute(
            () -> {
              try (Socket sock = s) {
                sock.setSoTimeout(45000);
                sock.setTcpNoDelay(true);
                serve(sock);
              } catch (Exception ignored) {
              } finally {
                sockets.remove(s);
              }
            });
      } catch (Exception ignored) {
      }
    }
  }

  interface Recorder {
    void add(JSONObject entry);
  }

  volatile Recorder recorder;

  static class Entry {
    String source, dest;
    JSONObject row;
    boolean visible;
  }

  final Deque<Entry> log = new ArrayDeque<>();

  synchronized void record(Transfer t, String status) {
    Share f = shares.get(t.file);
    if (t.recorded || f == null) return;
    try {
      Entry e = new Entry();
      e.source = f.owner;
      e.dest = t.receiver;
      e.visible = t.visible;
      e.row =
          new JSONObject()
              .put("name", f.name)
              .put("from", label(f.owner))
              .put("to", label(t.receiver))
              .put("size", f.size)
              .put("received", t.received)
              .put("phase", status)
              .put("at", now());
      t.recorded = true;
      log.addFirst(e);
      while (log.size() > 100) log.removeLast();
      if (recorder != null) recorder.add(e.row);
    } catch (Exception ignored) {
    }
  }

  synchronized void expire(java.util.function.Predicate<Transfer> remove, String status) {
    transfers
        .values()
        .removeIf(
            t -> {
              if (!remove.test(t)) return false;
              record(t, status);
              return true;
            });
  }

  public synchronized void close() {
    closed = true;
    expire(t -> true, "cancelled");
    try {
      listener.close();
    } catch (Exception ignored) {
    }
    for (Socket s : sockets)
      try {
        s.close();
      } catch (Exception ignored) {
      }
    workers.shutdownNow();
  }

  boolean online(String id) {
    User u = users.get(id);
    return u != null && now() - u.last < 30000;
  }

  String label(String id) {
    User u = users.get(id);
    return (u == null ? "Offline" : u.name) + " · " + id.substring(0, 4).toUpperCase(Locale.US);
  }

  synchronized void clean() {
    expire(
        t ->
            !online(t.receiver)
                || !online(shares.get(t.file).owner)
                || now() - t.changed
                    > (t.phase.equals("ask") ? 60000 : t.phase.equals("live") ? 7200000 : 12000),
        "expired");
    shares.values().removeIf(f -> !online(f.owner));
  }

  synchronized void leave(String uid) {
    expire(t -> uid.equals(t.receiver) || uid.equals(shares.get(t.file).owner), "cancelled");
    users.remove(uid);
    shares.values().removeIf(f -> uid.equals(f.owner));
  }

  volatile boolean broadcast;

  synchronized void broadcast(boolean enabled) {
    broadcast = enabled;
    if (!enabled) for (Entry e : log) e.visible = false;
    for (Transfer t : transfers.values())
      t.visible = enabled && (t.phase.equals("ask") || t.phase.equals("live"));
  }

  synchronized JSONObject state() throws Exception {
    return state("");
  }

  JSONArray activity(boolean hostView) throws Exception {
    JSONArray list = new JSONArray();
    for (Transfer t : transfers.values()) {
      Share f = shares.get(t.file);
      if (t.recorded || f == null || (!hostView && !t.visible)) continue;
      list.put(
          new JSONObject()
              .put("name", f.name)
              .put("from", label(f.owner))
              .put("to", label(t.receiver))
              .put("size", f.size)
              .put("received", t.received)
              .put("phase", t.phase));
    }
    return list;
  }

  synchronized JSONObject state(String who) throws Exception {
    JSONArray d = new JSONArray(), files = new JSONArray(), events = new JSONArray();
    for (String id : users.keySet()) if (online(id)) d.put(label(id));
    for (Share f : shares.values())
      files.put(
          new JSONObject()
              .put("id", f.id)
              .put("name", f.name)
              .put("size", f.size)
              .put("open", f.open)
              .put("mine", who.equals(f.owner))
              .put("by", label(f.owner)));
    for (Transfer t : transfers.values()) {
      Share f = shares.get(t.file);
      if (f == null) continue;
      boolean sender = who.equals(f.owner);
      if (!sender && !who.equals(t.receiver)) continue;
      events.put(
          new JSONObject()
              .put("id", t.id)
              .put("file", t.file)
              .put("peer", label(sender ? t.receiver : f.owner))
              .put("sender", sender)
              .put("phase", t.phase)
              .put(
                  "address",
                  t.phase.equals("live") ? users.get(sender ? t.receiver : f.owner).ip : "")
              .put("sdp", sender ? t.answer : t.offer));
    }
    JSONArray history = new JSONArray();
    for (Entry e : log)
      if (who.isEmpty() || who.equals(e.source) || who.equals(e.dest) || (broadcast && e.visible))
        history.put(e.row);
    JSONObject result =
        new JSONObject()
            .put("history", history)
            .put("devices", d)
            .put("files", files)
            .put("events", events)
            .put("me", who.isEmpty() ? "" : label(who));
    if (who.isEmpty() || broadcast) result.put("activity", activity(who.isEmpty()));
    return result;
  }

  synchronized String act(String uid, JSONObject j) throws Exception {
    if (!users.containsKey(uid)) throw new IOException();
    String op = j.optString("op"), id = j.optString("id");
    Share f = shares.get(id);
    if (op.equals("share")) {
      long size = j.getLong("size");
      if (size < 0 || size > 50000000000L || shares.size() >= 300) throw new IOException();
      f = new Share();
      f.owner = uid;
      f.name = safe(j.getString("name"));
      f.size = size;
      f.open = j.optBoolean("open", false);
      shares.put(f.id, f);
      return f.id;
    }
    if (f != null && f.owner.equals(uid)) {
      if (op.equals("remove")) {
        expire(t -> id.equals(t.file), "cancelled");
        shares.remove(id);
        return "ok";
      }
      if (op.equals("policy")) {
        f.open = j.getBoolean("open");
        return "ok";
      }
    }
    if (op.equals("request")
        && f != null
        && !f.owner.equals(uid)
        && online(f.owner)
        && transfers.size() < 64) {
      for (Transfer old : transfers.values())
        if (old.file.equals(id)
            && old.receiver.equals(uid)
            && (old.phase.equals("ask") || old.phase.equals("live"))) return old.id;
      Transfer t = new Transfer();
      t.visible = broadcast;
      t.file = id;
      t.receiver = uid;
      t.phase = f.open ? "live" : "ask";
      transfers.put(t.id, t);
      return t.id;
    }
    Transfer t = transfers.get(id);
    if (t == null) throw new IOException();
    f = shares.get(t.file);
    if (f == null) throw new IOException();
    boolean sender = uid.equals(f.owner);
    if (!sender && !uid.equals(t.receiver)) throw new IOException();
    if (t.recorded) throw new IOException();
    if (op.equals("cancel") || op.equals("fail")) {
      t.phase = op.equals("fail") ? "failed" : "cancelled";
      t.offer = t.answer = "";
    } else if (sender && t.phase.equals("ask") && (op.equals("allow") || op.equals("deny"))) {
      t.phase = op.equals("allow") ? "live" : "declined";
    } else if (t.phase.equals("live")) {
      if (op.equals("offer") && sender && t.offer.isEmpty()) t.offer = j.getString("sdp");
      else if (op.equals("answer") && !sender && !t.offer.isEmpty() && t.answer.isEmpty())
        t.answer = j.getString("sdp");
      else if (op.equals("progress") && !sender && !t.answer.isEmpty()) {
        long n = j.getLong("bytes");
        if (n > f.size || n < 0) throw new IOException();
        t.received = Math.max(t.received, n);
      } else if (op.equals("done") && !sender && !t.answer.isEmpty()) {
        t.received = f.size;
        t.phase = "done";
        t.offer = t.answer = "";
      } else throw new IOException();
    } else throw new IOException();
    t.changed = now();
    if (!t.phase.equals("ask") && !t.phase.equals("live")) record(t, t.phase);
    return "ok";
  }

  static String safe(String n) {
    n = n.replaceAll("[\\p{Cntrl}\\\\/:*?\"<>|\\u202a-\\u202e]", "_").trim();
    if (n.startsWith(".") || n.isEmpty()) n = "file" + n;
    if (n.length() > 115) n = n.substring(n.length() - 115);
    return n;
  }

  static String line(InputStream in) throws IOException {
    StringBuilder s = new StringBuilder();
    for (int a = 0; a < 8192; a++) {
      int c = in.read();
      if (c < 0) throw new EOFException();
      if (c == 10) return s.toString().trim();
      s.append((char) c);
    }
    throw new IOException();
  }

  static String text(InputStream in, long length) throws Exception {
    if (length < 0 || length > 32768) throw new IOException();
    byte[] b = new byte[(int) length];
    new DataInputStream(in).readFully(b);
    return new String(b, "UTF-8");
  }

  static void header(OutputStream o, int code, String type, long size, String extra)
      throws Exception {
    o.write(
        ("HTTP/1.1 "
                + code
                + " "
                + (code < 300 ? "OK" : "Error")
                + "\r\nContent-Type: "
                + type
                + "\r\nContent-Length: "
                + size
                + "\r\n"
                + "Connection: close\r\n"
                + "Cache-Control: no-store\r\n"
                + "Referrer-Policy: no-referrer\r\n"
                + "X-Content-Type-Options: nosniff\r\n"
                + "X-Frame-Options: DENY\r\n"
                + "Content-Security-Policy: default-src 'self'; img-src 'self' blob:; media-src"
                + " 'self' blob:; script-src 'unsafe-inline'; style-src 'unsafe-inline';"
                + " frame-ancestors 'none'; base-uri 'none'\r\n"
                + extra
                + "\r\n")
            .getBytes("US-ASCII"));
  }

  static void reply(OutputStream o, int code, String body) throws Exception {
    byte[] b = body.getBytes("UTF-8");
    header(o, code, "text/plain; charset=UTF-8", b.length, "");
    o.write(b);
  }

  void serve(Socket s) throws Exception {
    InputStream in = new BufferedInputStream(s.getInputStream(), 65536);
    OutputStream o = s.getOutputStream();
    String[] req = line(in).split(" ");
    if (req.length != 3) return;
    String path = req[1];
    boolean post = req[0].equals("POST"), head = req[0].equals("HEAD");
    Map<String, String> h = new HashMap<>();
    for (int z = 0; z < 64; z++) {
      String a = line(in);
      if (a.isEmpty()) break;
      int c = a.indexOf(':');
      if (c < 1) return;
      h.put(a.substring(0, c).toLowerCase(Locale.US), a.substring(c + 1).trim());
    }
    if (!host.equals(h.get("host"))
        || h.containsKey("transfer-encoding")
        || (!post && !head && !req[0].equals("GET"))
        || (post
            && (!"1".equals(h.get("x-room"))
                || !h.getOrDefault("origin", "http://" + host).equals("http://" + host)))) {
      reply(o, 403, "Wrong room");
      return;
    }
    long len = Long.parseLong(h.getOrDefault("content-length", "0"));
    if (len < 0 || len > 32768) {
      reply(o, 413, "Request too large");
      return;
    }
    if (path.equals("/") && !post) {
      header(o, 200, "text/html; charset=UTF-8", page.length, "");
      if (!head) o.write(page);
      return;
    }
    if (path.equals("/join") && post) {
      JSONObject j = new JSONObject(text(in, len));
      String k = j.optString("code");
      Deque<Long> q =
          attempts.computeIfAbsent(s.getInetAddress().getHostAddress(), x -> new ArrayDeque<>());
      synchronized (q) {
        while (!q.isEmpty() && now() - q.peek() > 60000) q.remove();
        if (q.size() >= 6) {
          reply(o, 429, "Wait one minute before retrying");
          return;
        }
        if (!secret.equals(k) && !pin.equals(k)) {
          q.add(now());
          reply(o, 403, "Check the room code");
          return;
        }
      }
      String id = key();
      String n = safe(j.optString("name", "Guest"));
      if (users.size() >= 100) {
        reply(o, 429, "Room full");
        return;
      }
      users.put(
          id,
          new User(n.substring(0, Math.min(n.length(), 30)), s.getInetAddress().getHostAddress()));
      header(
          o,
          200,
          "text/plain",
          0,
          "Set-Cookie: air=" + id + "; HttpOnly; SameSite=Strict; Path=/\r\n");
      return;
    }
    String id = "";
    for (String a : h.getOrDefault("cookie", "").split(";"))
      if (a.trim().startsWith("air=")) id = a.trim().substring(4);
    User u = users.get(id);
    if (u == null) {
      reply(o, 401, "Join the room first");
      return;
    }
    u.last = now();
    if (path.equals("/leave") && post) {
      leave(id);
      header(
          o,
          200,
          "text/plain",
          0,
          "Set-Cookie: air=; HttpOnly; SameSite=Strict; Path=/; Max-Age=0\r\n");
      return;
    }
    if (path.equals("/state")) {
      reply(o, 200, state(id).toString());
      return;
    }
    if (path.equals("/act") && post) {
      try {
        reply(o, 200, act(id, new JSONObject(text(in, len))));
      } catch (Exception e) {
        reply(o, 403, "Request expired or not permitted");
      }
      return;
    }
    reply(o, 404, "Not available");
  }
}
