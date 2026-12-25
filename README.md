[![Latest Version](https://img.shields.io/github/v/release/thenewgessiko/echo-deezer-extension?color=blue)](https://github.com/thenewgessiko/echo-deezer-extension/releases/latest)

# Deezer Extension for Echo

Deezer extension for [Echo](https://github.com/brahmkshatriya/echo), maintained by **TheNewGessiko**.

## Advanced Diagnostics (DEV)

Open Echo → Extensions → Deezer → Developer → Diagnostic Mode (DEV).

- Diagnostic mode is disabled by default; no additional network requests are made.
- Monitor HTTP statuses, elapsed time, retries/redirects, gateway responses and authentication outcomes.
- The latest 200 diagnostic events are stored in memory. Reports use fixed operation labels, timings and counters; URLs, request/response bodies, account identifiers and credentials are excluded.
- Inspect, copy, export a TXT report to Downloads (Android 10+), or reset the session. Exported files remain on your device.
- Italian and English labels follow Echo's selected language when available.

## Installation

Download the EAPK from the [latest stable release](https://github.com/thenewgessiko/echo-deezer-extension/releases/latest), then open it in Echo.

## Development

- `dev`: test builds and GitHub Actions artifacts.
- `main`: stable source. Releases are published manually.
- Both workflows run the JVM diagnostic regression tests before building an EAPK.

## Credits

- Original extension: [LuftVerbot](https://github.com/LuftVerbot/echo-deezer-extension).
- Echo: [brahmkshatriya](https://github.com/brahmkshatriya/echo).
- [dzmedia](https://uhwotgit.fly.dev/uhwot/dzmedia): uhwot.
- See the original [license](LICENSE.md).
