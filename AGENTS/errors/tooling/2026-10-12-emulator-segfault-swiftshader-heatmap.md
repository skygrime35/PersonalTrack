---
symptom: "emulator vanishes while switching the global map Track mode to or from Heatmap; adb: no devices/emulators found; no app crash, no tombstone, no host OOM kill; apport: qemu-system-x86_64-headless signal 11"
domain: tooling
status: worked-around
first_seen: 2026-10-12
last_seen: 2026-10-12
---
# The emulator (host qemu) segfaults on the heatmap under `swiftshader_indirect`

## Symptom

On the Map tab, cycling "Track:" (Traces, Classic, Heatmap, Speed, Altitude) made the whole emulator
disappear: `adb devices` empty, the app process gone with it, no `FATAL EXCEPTION` and no native
crash in the guest log. Seen twice during the 0.23.0 work, reproduced on 2026-10-12 at the third
switch (Traces -> Classic -> Heatmap -> Speed): the heatmap was drawn, the app kept its pid, and the
emulator died 1.3 s after the tap leaving Heatmap. Android Emulator, API 35 image,
`-gpu swiftshader_indirect`, MapLibre Native Android 13.4.1, debug build of 0.23.0 (37a7a06).

## Location

- Host: `/home/ubuntu/android-sdk/emulator/qemu/linux-x86_64/qemu-system-x86_64-headless`
- App side involved, unchanged: `app/src/main/kotlin/com/personaltrack/map/TrackRenderer.kt`
  (`addHeatmapHalo`, a MapLibre `HeatmapLayer`, which renders into an offscreen framebuffer)
- Emulator tooling (machine-local, outside the repo): `/home/ubuntu/tools/personaltrack-emu/`
  (`emu-start.sh` starts with `-gpu swiftshader_indirect`); evidence in `runs/heatmap-flow/`

## Why it matters

It looked like an app crash on a production feature and cost two emulator sessions. It is the host
emulator process that crashes, in its GL translation path; the app does nothing a device's GPU
driver would not take, and nothing in the guest points at the app.

## Attempts

- 2026-10-12, reproduction with a trip recorded beforehand and `adb logcat -b crash -b main -b system
  -b events` captured to a file: the log ends with the tap on the Track button; no `FATAL`, no
  `DEBUG` native crash, no `am_proc_died`, `am_crash` or low-memory kill. The device was gone right
  after, so `/data/tombstones` could not be listed; a guest-side native crash would have printed its
  backtrace to the crash buffer first, which stayed empty.
- Host side: `dmesg` has no OOM kill and no segfault line, but `/var/log/apport.log` records
  `called for global pid <qemu pid>, signal 11, core limit 0` for `qemu-system-x86_64-headless` at
  14:51, 15:47, 16:08 and 19:05 that day, every time with `-gpu swiftshader_indirect`. Apport ignores
  the binary (not from a package) and the core limit is 0: hence no dump anywhere.
- Same APK and user data, emulator restarted with `-gpu swangle_indirect` (ANGLE on SwiftShader
  Vulkan): 15 Track switches, three full rounds through Heatmap, no crash, heatmap drawn.

## Fix

No app change. Run the emulator with `-gpu swangle_indirect` for any map check (it also draws the
symbol icons, text labels and `line-dasharray` that `swiftshader_indirect` silently drops, see the
linked record). Started by hand, without `-wipe-data`, the AVD keeps its user data across a restart:
`emulator -avd personaltrack -no-window -no-audio -no-boot-anim -gpu swangle_indirect -accel on
-no-snapshot-save`.

## Recurrences

## Links

- `TODO.md` §2 (the closed entry "Emulator exits when the global map switches to HALO")
- `AGENTS/errors/map/2026-10-12-dashed-join-not-drawn.md` (same `swiftshader_indirect` GL path: no
  dash, icon or label drawn)
