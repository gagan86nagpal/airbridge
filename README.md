# AirBridge

## [↓ Download AirBridge for Android (v11 APK)](https://github.com/gagan86nagpal/airbridge/releases/download/v11/AirBridge.apk)

**Android 13+ · [Release notes and SHA-256](https://github.com/gagan86nagpal/airbridge/releases/tag/v11) · Android device testing in progress**

Share files over local Wi-Fi with people nearby. Only the Android host needs the app. Everyone else can join from a browser on iPhone, Android, Mac or Windows.

## See it in action

With **Ask every time**, the recipient requests a file and the sender decides whether to allow that download. The video goes directly between the two devices, without a copy on the host.

<table>
  <tr>
    <td width="54%" valign="top"><strong>1 · Request a file</strong><br><br><img src="docs/screenshots/request.png" width="100%" alt="Recipient sees Trip highlights.mp4 from the MacBook and taps Request."></td>
    <td width="46%" valign="top"><strong>2 · Approve once</strong><br><br><img src="docs/screenshots/approve.png" width="100%" alt="Sender can allow the iPhone to download the video once or decline."><br><br><strong>3 · Open the download</strong><br><br><img src="docs/screenshots/received.png" width="100%" alt="Downloads shows the filename, sender, size, time and Open button."></td>
  </tr>
</table>

*AirBridge v11 browser screens from a local test room with a sample video.*

## Start a room

1. **On Android:** Download the APK above and open it to install. If prompted, allow installs from the browser or file manager you used. You can turn that permission off again afterward.
2. **Choose a network:** Tap **Start sharing** for a local-only hotspot, or **Use existing Wi-Fi or hotspot** if everyone is already on the same network.
3. **Join:** Guests scan the Wi-Fi QR first if needed, then scan the room QR. On a laptop, enter the displayed `http://` address and six-digit room code instead. No account is required.
4. **Share:** Select **Ask every time** or **Allow everyone**, then **Choose files**. Selecting lists the filename and size; it does not upload the file to the host.
5. **Receive:** Tap **Request** or **Download**. The sender approves individual requests with **Allow once**. Keep both screens awake and the app or browser tabs open until the transfer finishes.

**Want to send someone the app?** Tap **Share AirBridge** on Android. It shares this public GitHub page, not your Wi-Fi password or room invite.

## Where do files go?

- **Android host:** Files received by the host go to `Downloads/AirBridge`. Tap **Open** in the app.
- **Guests:** Check your browser's downloads or the location you chose. If an automatic download was blocked, tap **Download again** before leaving. On iPhone check Safari's downloads and the Files app.
- **Leaving:** **Leave room** stops your transfers and removes your shared listings. **End room** closes the room for everyone. Unsharing cannot recall copies already saved by recipients.

## Privacy and limits

Use a **trusted private network**. The browser page and signalling use local HTTP, not HTTPS. WebRTC encrypts file transport, but the room does not independently verify people's identities. Device names are self-reported. Keep the room QR and PIN private.

- Everyone in the room sees shared names and sizes. **Ask every time** is the default. **Allow everyone** lets room members download without asking.
- The host sees who is sending what to whom and can enable room-wide activity. It retains the latest 100 transfer records locally, not the transferred content. Use **Transfer history → Clear history** to erase the saved log.
- A room expires after two hours. The app allows files up to **50 GB** each. This is a validation limit, not a tested end-to-end guarantee. Browser storage, memory, available disk space and network speed can impose lower limits.
- If peers cannot connect, check that both are on the same private network, not an isolated guest network. There is no cloud or relay fallback. A local-only hotspot may not provide internet access.

## For geeks: how the transfer works

```text
                  Android host
         HTTP room + WebRTC signalling
            /                     \
   filenames, approvals         SDP, progress
          /                         \
     Mac browser  === DataChannel ===  iPhone browser
                        file bytes
```

**Control plane.** A foreground Android service binds a small HTTP server to the selected local address on port 8080. The bundled web client joins with a QR token or PIN. It polls room state and exchanges approval decisions, SDP offers and answers. Only the sender can approve a request. The Android host runs the same client in a WebView with a native bridge for the file picker, downloads, QR codes and host controls.

**Data plane.** Once approved, peers negotiate an ordered WebRTC DataChannel using local ICE candidates, with no configured external STUN or TURN servers. The sender reads a file stream and sends binary messages of up to 16 KiB. The sender checks `bufferedAmount` and receiver acknowledgements to limit outstanding data. Peer-to-peer describes the application path: a router or hotspot may still forward the Wi-Fi frames.

**Receiving.** Android writes incoming data incrementally through MediaStore. A browser may use a writable file handle, temporary IndexedDB storage or an in-memory Blob, depending on size and browser capabilities. The receiver checks the byte count before reporting completion. A completed transfer does not prove the browser saved the final file to disk.

## Build and test

On macOS or Linux, use JDK 17, Android SDK Platform 36, Build Tools 36.0.0, `curl`, `shasum`, `zip` and `openssl`.

```sh
git clone https://github.com/gagan86nagpal/airbridge.git
cd airbridge
export ANDROID_HOME=/path/to/Android/sdk
./build.sh test
./build.sh
```

The build uses `aapt2`, `javac`, D8, `zipalign` and `apksigner`. It downloads pinned, checksum-verified dependencies and produces `build/AirBridge.apk`. By default it generates a local development key under `build/`. Keep that key private. A locally signed APK cannot update a release signed with another key. The package ID `app.airbridge.v8` is retained for upgrade compatibility.

Optional browser integration test, after `./build.sh test`, with Node.js and Chrome installed:

```sh
npm install --no-save --package-lock=false playwright-core
npx playwright-core install webkit
node tests/embedded.cjs
```

This exercises two-way transfers between Chrome and WebKit with a simulated Android bridge. It does not replace testing on a physical Android device.

### Source map

| File | Purpose |
| --- | --- |
| [Main.java](src/Main.java) | Android setup, QR codes, share sheet and history |
| [Host.java](src/Host.java) | Hotspot and room service |
| [HostClient.java](src/HostClient.java) | Embedded host client and Android storage |
| [Room.java](src/Room.java) | Membership, permissions and signalling |
| [index.html](assets/index.html) | Shared browser UI and WebRTC transfers |

QR codes use [ZXing](https://github.com/zxing/zxing) under the [Apache License 2.0](assets/Apache-2.0.txt).
