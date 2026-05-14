# udhproxy

Tiny on-device HTTP proxy that makes ADB authorization survive on Sunmi POS
terminals (V1s and similar) without root.

A single ~25 KB APK that runs a foreground service listening on
`127.0.0.1:8080`. It forges responses for the Sunmi UDH (USB Debug Helper)
cloud endpoints so that `autoLoginDebug()` always allows ADB. Every other
HTTP/HTTPS request is forwarded transparently — the device keeps its normal
internet.

## The problem this solves

Sunmi devices ship a system app `com.woyou.udh` that hijacks the standard
Android ADB authorization dialog. Instead of the familiar "Allow USB
debugging? \[ \] Always allow from this computer" prompt, the framework calls
into UDH's `IDebugService.openDebug(key, fingerprints)`. UDH then calls
`IDebugCallback.allowUsbDebugging(false, key)` — **`alwaysAllow=false`** — so
your host's public key never lands in `/data/misc/adb/adb_keys` and the
authorization lives only in `adbd`'s RAM. Every USB unplug or `adbd` restart
loses it.

To decide whether to allow at all, UDH calls `autoLoginDebug()`:

```text
OverDate cached?  →  if its `overdue` is in the future, allow.
channel cached == "sunmi" (default)?  →  allow.
DebugOpen.openDebug == 2?  →  allow.
otherwise  →  silently fail. No dialog. ADB stays unauthorized.
```

The cache is filled from `http://api.sunmi.com/api/manage/app/udh/1.0/`:

- `?service=/getDebugChannelInfo` writes the channel for your MSN.
- `?service=/isOpenDebug` writes `DebugOpen`.
- `?service=/loginAndUploadInfo` writes `OverDate` (only after a real phone
  SMS login).

On a fresh device with `pm clear com.woyou.udh` (or right after a factory
reset, before WiFi is up) the channel is empty → defaults to `"sunmi"` →
auto-allow works. Once UDH reaches the cloud and sees the device's actual
reseller channel, the cached value becomes non-default and silent denial
takes over forever.

## What this proxy does

When you set the device's Wi-Fi proxy to `127.0.0.1:8080`, UDH's OkHttp
client routes the cloud calls through it. The proxy:

- Returns `{"channel":"sunmi"}` for `/getDebugChannelInfo` — keeps channel at
  default → auto-allow.
- Returns `{"openDebug":2}` for `/isOpenDebug` — secondary auto-allow trigger.
- Returns a 10-year-in-the-future `overdue` for `/loginAndUploadInfo` — would
  yield a persistent `OverDate` cache entry if the login screen ever runs.
- Forwards every other request (including HTTPS via the `CONNECT` method) to
  its real destination — your device keeps a normal internet connection for
  everything else.

The responses are plain JSON. UDH only DES-encrypts the request body, never
the response — see `MD5Req.md5()` and the use of `Gson.fromJson` in
`DebugHelperModel`. No certificate pinning either; the API base URL is
`http://`, so no MITM cert dance is needed.

## Build

```bash
./gradlew :app:assembleRelease
# → app/build/outputs/apk/release/app-release.apk  (~25 KB)
```

R8 is enabled in release; `kotlin-stdlib` is shrunk to only what's used.
The APK is signed with the AGP debug keystore so it installs ad hoc.

For day-to-day:

```bash
./gradlew :app:installRelease
```

Requirements: JDK 17 or 21, Android SDK with platform 35 and build-tools 35.

## Install + wire

```bash
adb install -r app-release.apk
```

1. Launch **UDH Proxy** from the app drawer. The foreground service starts on
   first open.
2. On the device: **Wi-Fi → long-press your SSID → Modify network → Advanced
   options → Proxy: Manual**, host `127.0.0.1`, port `8080`. Save.
3. Toggle Wi-Fi off and on so the proxy setting kicks in.
4. Reconnect the USB cable. `autoLoginDebug()` now sees the forged
   `channel="sunmi"` and silently allows ADB.

A foreground notification stays in the status bar with `forged` /
`forwarded` / `tunneled` counters. `BootReceiver` auto-restarts the service
after reboot.

## Footprint

| | size |
|---|---|
| Release APK | ~25 KB |
| Dalvik heap | ~850 KB |
| Native heap | ~2.8 MB |

Single `Object` proxy, fixed thread pool of 8 daemon workers, raw `Socket`
+ `ServerSocket` I/O. No AndroidX, no Compose, no networking library.

## File map

```
app/src/main/kotlin/com/frappy/udhproxy/
├── UdhProxy.kt          ← HTTP/HTTPS forward proxy + UDH interception
├── UdhProxyService.kt   ← Foreground service + notification + channel
├── MainActivity.kt      ← Plain Activity, programmatic LinearLayout UI
└── BootReceiver.kt      ← Restart the service after reboot
```

## Tested on

- Sunmi V1s-G (B0182, Android 6.0, MTK).

Other Sunmi models that share the `com.woyou.udh` 2.x family should work
unchanged. If your model uses a different API base URL, edit
`UdhProxy.forgeUdh()` accordingly.

## Caveats

- The TCP/IP ADB transport on this firmware never reaches UDH at all — the
  framework's customAdbPublicKeyConfirmation path is broken — so this only
  fixes the USB transport. Wi-Fi ADB requires either a working OEM build or
  root.
- Setting Wi-Fi proxy may bypass apps that explicitly call `OkHttpClient
  .Builder().proxy(Proxy.NO_PROXY)`. Sunmi UDH uses the default proxy
  selector, so it's covered.
- Don't expose the proxy beyond `127.0.0.1` on untrusted networks — it's a
  transparent forwarder for any host on the device.

## License

MIT. See [LICENSE](LICENSE).
