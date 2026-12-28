const { chromium, webkit } = require("playwright-core");
const assert = require("node:assert/strict"),
  fs = require("fs"),
  crypto = require("crypto");
const proc = require("child_process").spawn("java", [
  "-cp",
  "build/test:build/deps/json.jar",
  "app.airbridge.v8.Test",
]);
proc.stderr.pipe(process.stderr);
proc.stdout.once("data", async (d) => {
  const [pin, secret] = d.toString().trim().split(" ");
  const b = await chromium.launch({ channel: "chrome" });
  let w;
  try {
    w = await webkit.launch();
    let a = await b.newPage({ viewport: { width: 412, height: 830 } }),
      c = await w.newPage({ viewport: { width: 390, height: 820 } }),
      url = "http://127.0.0.1:18891/";
    for (let p of [a, c]) {
      p.on("pageerror", (e) => console.error(e.message));
      p.setDefaultTimeout(18000);
    }
    let r = await a.request.post(url + "join", {
      headers: { "X-Room": "1" },
      data: { name: "Pixel", code: pin },
    });
    assert.equal(r.status(), 200);
    await a.addInitScript(() => {
      window.calls = [];
      window.parts = [];
      window.PixelNative = {
        call(path, data) {
          let x = new XMLHttpRequest();
          x.open(path === "act" ? "POST" : "GET", "/" + path, false);
          x.setRequestHeader("X-Room", "1");
          x.send(path === "act" ? data : null);
          return x.responseText;
        },
        control(op) {
          calls.push(op);
        },
        details() {
          return JSON.stringify({
            ssid: "Test room",
            url: "http://local",
            pin: "123456",
          });
        },
        begin() {
          parts.length = 0;
          return "";
        },
        write(id, b) {
          parts.push(b);
          return "";
        },
        finish() {
          return "";
        },
        abort() {},
        open() {
          calls.push("open");
        },
      };
    });
    const html = fs.readFileSync("assets/index.html", "utf8");
    const policy = fs
      .readFileSync("src/HostClient.java", "utf8")
      .split("String HOST_POLICY =")[1]
      .split('";')[0]
      .replace(/"\s*\+\s*"/g, "")
      .trim()
      .slice(1);
    assert(policy.includes("form-action 'none'"));
    // Emulate the Android asset response; the test bridge calls the loopback fixture.
    await a.route(url, (route) =>
      route.fulfill({
        status: 200,
        contentType: "text/html; charset=UTF-8",
        headers: { "Content-Security-Policy": policy + "; connect-src 'self'" },
        body: html,
      }),
    );
    await a.goto(url);
    await a.waitForSelector("#hostPanel:visible");
    await a.waitForSelector("#room:visible");
    await a.click("#wifiQR");
    await a.click("#roomQR");
    await a.click("#hostHistory");
    await a.click("#shareApp");
    assert.deepEqual(await a.evaluate(() => calls), [
      "wifi",
      "room",
      "history",
      "shareApp",
    ]);
    console.log("Embedded autojoin, QR and history dispatch OK");
    await c.goto(url + "#" + secret);
    await c.click("form button");
    await c.waitForSelector("#room:visible");
    let data = crypto.randomBytes(3212345);
    await c.setInputFiles("#pick", {
      name: "test.bin",
      mimeType: "application/octet-stream",
      buffer: data,
    });
    await a.getByText("Request", { exact: true }).click();
    await c.getByText("Allow once").click();
    await a.waitForSelector("#downloads button");
    let parts = await a.evaluate(() => parts);
    assert(
      Buffer.concat(parts.map((v) => Buffer.from(v, "base64"))).equals(data),
    );
    console.log("WebKit -> embedded mock bridge: exact byte match");
    await a.click("#all");
    await a.setInputFiles("#pick", {
      name: "sent.bin",
      mimeType: "application/octet-stream",
      buffer: data,
    });
    const download = c.waitForEvent("download");
    await c.getByText("Download", { exact: true }).click();
    const dl = await download;
    assert(fs.readFileSync(await dl.path()).equals(data));
    console.log("Embedded mock -> WebKit download: exact byte match");
    await a.click("#leave");
    assert((await a.evaluate(() => calls)).includes("end"));
    console.log("End room action OK");
  } catch (e) {
    console.error(e);
    process.exitCode = 1;
  } finally {
    if (w) await w.close();
    await b.close();
    proc.stdin.end("x");
  }
});
