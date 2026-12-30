<div align="center"><strong>Mellowtel Android</strong></div>
<div align="center">Monetize your Android app.<br />Open-Source, Consensual, Transparent.</div>
<br />
<div align="center">
<a href="https://www.mellowtel.com/">Website</a>
<span> · </span>
<a href="https://github.com/mellowtel-inc/android-sdk">GitHub</a>
<span> · </span>
<a href="https://discord.gg/GC8vwpDWC9">Discord</a>
</div>

<br/>

<div align="center">

![Kotlin](https://img.shields.io/badge/kotlin-%237F52FF.svg?logo=kotlin&logoColor=white)
![Android](https://img.shields.io/badge/Android-7.0%2B%20(API%2024)-3DDC84.svg?logo=android&logoColor=white)
![License: LGPL v3](https://img.shields.io/badge/License-LGPL_v3-blue.svg)

</div>

---

# Introduction ℹ️

With Mellowtel's open-source library, your users can decide if they want to support you by sharing a
fraction of their unused internet bandwidth. Trusted partners — from startups to non-profits — access
the internet to retrieve publicly available data, and you get paid for it.

**Mellowtel Android** brings that model to **Android apps**. It's the Android sibling of
[`mellowtel-js`](https://github.com/mellowtel-inc/mellowtel-js) (browser extensions),
[`mellowtel-electron`](https://github.com/mellowtel-inc/mellowtel-electron) (desktop apps),
[`mellowtel-windows`](https://github.com/mellowtel-inc/mellowtel-windows) (.NET), and
[`mellowtel-tizen`](https://github.com/mellowtel-inc/mellowtel-tizen) (Samsung TV) — and speaks the
same backend protocol, so a phone becomes a first-class node in the same network.

# Key Features 🎯

- **Easy to use** — add the library and call three methods.
- **Open-source** — every line is auditable.
- **Consensual & opt-out by default** — users are opted out until they explicitly opt in, and can opt
  out anytime. `start()` is a no-op without consent.
- **Non-intrusive & private** — no personal data is collected; only public pages requested by the
  network are fetched. Work runs in a hidden WebView or a plain HTTP fetch — no visible UI, no
  interference with your app.
- **Resource-friendly** — one WebView at a time, recycled on age and use; 60s cap per job; 15,000
  jobs/day per device.
- **Survives Doze** — a foreground service keeps the node alive with the screen off, verified in deep
  idle.

> **v1 scope:** no screenshots. `htmlVisualizer` / `fullpageScreenshot` jobs are handled as ordinary
> HTML crawls (see [Limitations](#limitations-v1)).

# Getting started 🚀

You need an **integration id** from Mellowtel.

**Requirements:** `minSdk 24` (Android 7.0), JDK 17, AGP 8.x.

## Install

Current version: **0.1.0** (beta). See the [changelog](CHANGELOG.md).

The SDK is on Maven Central, so its own dependencies (OkHttp, Gson, coroutines, AndroidX) come with it:

```kotlin
// app/build.gradle.kts
dependencies {
    implementation("com.mellowtel:android-sdk:0.1.0")
}
```

`mavenCentral()` must be in your repositories, which new Android projects already have.

<details>
<summary>Using the .aar file instead</summary>

An `.aar` file carries no dependency information, so add these yourself. Without them the app builds
but crashes on `Mellowtel.init()` with `NoClassDefFoundError: com.google.gson.Gson`.

```kotlin
dependencies {
    implementation(files("libs/mellowtel-android.aar"))
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.google.code.gson:gson:2.11.0")
}
```

</details>

## Google Play

Before you ship to Google Play, read Google's
[Device and Network Abuse policy](https://support.google.com/googleplay/android-developer/answer/16559646)
and [SDK Requirements](https://support.google.com/googleplay/android-developer/answer/13323374). They
limit apps that offer proxy services to third parties, and they make you responsible for the SDKs in
your app. Talk to us on [Discord](https://discord.gg/GC8vwpDWC9) before you publish a Play Store app
with this SDK.

## Permissions

Nothing to declare — the SDK's manifest merges into yours and contributes `INTERNET`,
`ACCESS_NETWORK_STATE`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_DATA_SYNC`, `POST_NOTIFICATIONS`,
and the service itself.

On **Android 13+ you must request `POST_NOTIFICATIONS` at runtime.** The foreground service
notification is mandatory — without it Android stops the service and the node earns nothing.

# Quickstart

```kotlin
// once, early — Application.onCreate() is the natural place
Mellowtel.init(context, "YOUR_INTEGRATION_ID")

// from an Activity — nothing runs until the user opts in
Mellowtel.requestConsent(
    activity,
    ConsentManager.ConsentConfig(benefit = "free access to Pro features")
) { accepted ->
    if (accepted) Mellowtel.start(activity)
}
```

Prefer your own consent UI? Skip `requestConsent()` and call `Mellowtel.optIn()` / `optOut()` from
your settings screen, then `start()`.

Add a settings entry that lets users change their mind:

```kotlin
Mellowtel.showConsentSettings(activity)   // turning it on starts the node, turning it off stops it
```

Watch `adb logcat -s Mellowtel` for `WebSocket connected as mllwtl_…` — that means the SDK connected
and your app is a live node.

## Consent dialog

`ConsentConfig` controls the built-in dialog; every field is optional.

| Field | Default |
|---|---|
| `benefit` | none — completes "In return, you get ___." Empty drops that sentence |
| `title` | `Support Developer` |
| `subtitle` | `Help keep this app free` |
| `acceptLabel` | `Accept — Support Developer` |
| `declineLabel` | `Decline` |
| `termsUrl` / `privacyUrl` | Mellowtel's pages |

Give users a visible way to opt out: link `showConsentSettings()` from your settings screen, or add
your own toggle calling `optOut()`. The dialog promises exactly that.

# API

| Method | Description |
|---|---|
| `init(context, integrationId)` | Load + persist node identity and key. No network. Call before `start()`. |
| `requestConsent(activity, config, cb)` | Ask once and save the choice. Later calls show nothing and return the saved answer. |
| `showConsentSettings(activity, config, cb)` | Let the user turn sharing on or off; starts or stops the node. |
| `start(context)` / `stop(context)` | Connect (gated on opt-in) / disconnect and stop the service. |
| `optIn(context)` / `optOut(context)` | Set consent from your own UI. `optOut` also stops the service. |
| `isOptedIn(context)` → `Boolean` | Current consent state. |
| `getOptInStatus(context)` → `Boolean?` | Same, but `null` if the user was never asked. |
| `getNodeId(context)` → `String` | Stable `mllwtl_<id>_<rand>` node id. |
| `getConnectionState()` → `ConnectionState` | `DISCONNECTED` / `CONNECTING` / `CONNECTED` / `RECONNECTING`. |
| `setLoggingEnabled(Boolean)` | Silence SDK logging in release builds. |
| `getTotalRequestCount(context)` | Lifetime job count. |
| `getDailyRequestCount(context)` | Today's count. |
| `getRequestCountForDate(context, "YYYY-MM-DD")` | Count for one date. |
| `getDailyRequestsHistory(context)` → `Map<String, Int>` | Full date → count history. |
| `getRequestCountsInRange(context, start, end)` | Counts across a date range, inclusive. |

## ProGuard / R8

Nothing to add. The SDK ships its own keep rules, and it is tested in an app with R8 shrinking on.

# How it works & what leaves the device

While the user is opted in, a foreground service connects to `wss://ws.mellow.tel`, receives jobs to
fetch **public** web pages, does so in a hidden WebView or a plain HTTP fetch (never a visible screen),
converts the result to Markdown, and uploads it to `https://request.mellow.tel/`.

- **To the server:** an anonymous node id, your app's package name, SDK version, platform, reported speed.
- **In results:** the fetched **public page's** HTML/Markdown for the requested URL. Never the user's
  browsing data, cookies, or identity.

- **When connecting:** the SDK first asks `https://api.mellow.tel/approval` whether the node may
  connect, sending the node id, your app's package name and the SDK version. A "no" is asked again
  after 30 minutes.

**Jobs stay on the public internet.** Requests to the phone itself or the user's own network (router,
cameras, NAS) are blocked. Known gap: WebView doesn't show the SDK where every redirect leads and
doesn't report WebSocket or WebRTC connections, so a hostile page may still send a request there.

A persistent notification ("Mellowtel Active") is visible whenever sharing is on. This is required by
Android, not optional.

# Limitations (v1)

- **No screenshots** — `htmlVisualizer` / `fullpageScreenshot` are parsed but not implemented; those
  jobs are handled as ordinary HTML crawls.
- **Speed is not measured** — `SpeedTest` reports a fixed 100 Mbps.
- **Markdown differs slightly** from the other SDKs, which use `turndown`; this one ships a
  purpose-built single-pass converter.
- **Battery optimisation** — aggressive OEM battery managers may stop the service after long periods
  with the screen off. Doze itself is handled.

# Development

```bash
./gradlew :sdk:assembleRelease    # sdk/build/outputs/aar/sdk-release.aar
./gradlew :sdk:test               # unit tests
./gradlew :sdk:publishToMavenLocal -PRELEASE_SIGNING_ENABLED=false   # local test of the published package
```

Releases go to Maven Central with `./gradlew :sdk:publishToMavenCentral`. It needs a Central Portal
token and a signing key in `~/.gradle/gradle.properties`, never in this repo. Unsigned uploads are
refused.

Requires an Android SDK with platform 34 (`local.properties` → `sdk.dir`, or `ANDROID_HOME`).

A demo app lives on the [`dev`](https://github.com/mellowtel-inc/android-sdk/tree/dev) branch: a test
harness with consent, start/stop, node id, connection state, live request counters, and a scrolling
SDK log. It consumes the SDK as a Gradle project dependency, not as the published package.

`Mellowtel.setTestEndpoints()` / `runTestJob()` exist for pointing a node at a local server during
development. They are **no-ops in release builds**.

# Support

Questions? Reach us on [Discord](https://discord.gg/GC8vwpDWC9). Ask the Mellowtel team for your
integration id.

# License 📜

GNU Lesser General Public License v3.0 (LGPL-3.0).
