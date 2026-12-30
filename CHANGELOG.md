# Changelog

## 0.1.0 (beta)

First public release of the Mellowtel Android SDK.

**What it does**
- Connects to the Mellowtel network with the user's consent and loads public web pages in a hidden
  WebView or a plain HTTP fetch.
- Asks for consent once, offers a settings screen to change the answer, and stops right away when the
  user opts out.
- Asks the backend for approval before connecting, and reconnects on its own after network changes.
- Restarts after a reboot or an app update, and keeps running with the screen off.
- Supports page actions (click, type, scroll, wait), HTML, Markdown and text results, and batch jobs.
- Blocks jobs from reaching the phone itself or the user's home network.
- Reports pages with a bad certificate as failed instead of uploading an empty page.
- Fails a job right away when its address is a file download, instead of waiting for the timeout.
- Limits work to one page at a time, 60 seconds per job and 15,000 jobs a day per device.

**Requirements**
- Android 7.0 (API 24) or newer.

**Known limits**
- No screenshots: those jobs run as ordinary HTML jobs.
- Speed is not measured yet; the SDK reports a fixed 100 Mbps.
- Plain `http://` pages fail unless the host app allows cleartext traffic.
- A hostile page could still reach the home network through redirects inside the page, WebSockets or
  WebRTC.
- On Android 15 and newer, apps that target API 35 or higher may have the service limited to six hours
  a day.
