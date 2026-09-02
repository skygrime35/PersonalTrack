---
symptom: "curl https://dl.google.com/android/repository/... returns HTTP 404 for every path; sdkmanager reports 'An error occurred while preparing SDK package ...: dl.google.com'"
domain: tooling
status: worked-around
first_seen: 2026-09-02
last_seen: 2026-09-02
---
# dl.google.com answers 404 over IPv6 from this host; SDK downloads must force IPv4

## Symptom

Every URL under `https://dl.google.com/android/repository/` (command-line tools zip, the
`repository2-3.xml` catalogue, platform-tools) returns a genuine Google "Error 404 (Not Found)"
page. `sdkmanager` fails with `An error occurred while preparing SDK package Android SDK
Platform-Tools: dl.google.com` while other packages from the same session install fine.

## Location

Host network path. `dl.google.com` resolves to IPv6 addresses first (`2a00:1450:4001:c15::*`);
`curl -6` gets 404, `curl -4` gets 200 on the same URL. The Android SDK lives in
`/home/ubuntu/android-sdk` (`local.properties` `sdk.dir`, `ANDROID_HOME` in `~/.bashrc`).

## Why it matters

The SDK was found missing on 2026-09-02 (cause not identified: neither this repo's scripts nor
`clean_disk.sh` touch it) and could not be reinstalled with the documented commands until the
IPv6 path was ruled out. Without the SDK, `lintDebug`, `assembleDebug`, `assemblePreprod` and
`assembleRelease` all fail with `SDK location not found`, which stops both deploy environments.

## Attempts

- 2026-09-02: `curl -fsSL` on the current command-line-tools URL: 404. Older URL: 404. The
  catalogue XML: 404, so not a stale filename. `curl -4`: 200.

## Fix

Download with IPv4 forced and run `sdkmanager` with the JVM pinned to IPv4:

```bash
curl -4 -fsSL -o cmdline-tools.zip \
  "$(curl -4 -fsSL https://developer.android.com/studio | grep -oE 'https://dl.google.com/android/repository/commandlinetools-linux-[0-9]+_latest\.zip' | head -1)"
unzip -q cmdline-tools.zip -d clt && mkdir -p ~/android-sdk/cmdline-tools \
  && mv clt/cmdline-tools ~/android-sdk/cmdline-tools/latest
export JAVA_TOOL_OPTIONS="-Djava.net.preferIPv4Stack=true"
yes | ~/android-sdk/cmdline-tools/latest/bin/sdkmanager --sdk_root=$HOME/android-sdk --licenses
~/android-sdk/cmdline-tools/latest/bin/sdkmanager --sdk_root=$HOME/android-sdk \
  "platform-tools" "platforms;android-35" "build-tools;35.0.0"
```

`platform-tools` needed a second, separate `sdkmanager` call before it installed cleanly.

## Recurrences

None yet.

## Links

- `AGENTS/DEPLOYMENT.md` § Host
- `AGENTS/COMMANDS.md`
