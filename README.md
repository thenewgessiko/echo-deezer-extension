[![Latest Version](https://img.shields.io/github/v/release/thenewgessiko/echo-deezer-extension?color=blue)](https://github.com/thenewgessiko/echo-deezer-extension/releases/latest)

# Echo Deezer Extension

Deezer provider for [Echo](https://github.com/brahmkshatriya/echo), maintained by **[TheNewGessiko](https://github.com/thenewgessiko)**.

## Stable — v1.0.1

- Corrected FLAC availability handling and ordered quality fallback: FLAC → MP3 320 kbps → MP3 128 kbps.
- Preserved both MP3 quality options and genuine FLAC availability based on the existing resolver.
- Propagated the resolved source quality and label to Echo; unverified format metadata is marked as a request.
- Added regression tests for fallback order, declared formats and the available quality options.

### Advanced diagnostics

- Opt-in **Developer → Diagnostic Mode (DEV)**, disabled by default.
- HTTP status codes, latency, HTTP exchanges, retries/redirects, network errors and cancellations.
- Gateway response errors, authentication attempts, recoveries and operation counters.
- Monitoring of Home, search, library, metadata, lyrics and stream resolution.
- Up to 200 recent diagnostic events, with no URLs, credentials, account identifiers, raw payloads or raw exception messages in the report.
- Copy a fresh report or export a TXT in `Downloads/Deezer-Diagnostics` (Android 10+).
- Reset diagnostics or disable the switch to end the current diagnostic session.
- Italian and English diagnostic labels.

The extension ID is preserved. Diagnostic mode adds no network requests and does not change the existing playback or metadata provider.

## Installation

Download the EAPK from the [latest stable release](https://github.com/thenewgessiko/echo-deezer-extension/releases/latest) and open it in Echo.

Extension updates are provided through this repository.

## Build and release

- `dev`: test preview builds, downloadable EAPK artifacts in Actions.
- `main`: stable EAPK artifacts are built on push or manual workflow dispatch.
- Both workflows run JVM diagnostic and audio-quality regression tests before building.
- Releases are published manually. No workflow creates or deletes GitHub releases.

Requires JDK 17 and Android SDK 36. Run `./gradlew :ext:test :app:assembleDebug` to test and build locally.

## Credits

- Original extension: [LuftVerbot](https://github.com/LuftVerbot/echo-deezer-extension).
- Echo: [brahmkshatriya](https://github.com/brahmkshatriya/echo).
- [dzmedia](https://uhwotgit.fly.dev/uhwot/dzmedia): uhwot.
- See the [license](LICENSE.md).
