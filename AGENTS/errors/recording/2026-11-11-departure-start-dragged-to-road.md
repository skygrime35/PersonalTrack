---
symptom: "a car's departure at 1 Hz drawn from the road, 60 m from where the car stood; the car-park exit missing; 14 start fixes moving at 1.1-2 m/s, then a 43 m step in 1 s under a 2.2 m/s reading"
domain: recording
status: fixed
first_seen: 2026-11-11
last_seen: 2026-11-11
---
# A departure's first fixes dragged onto the road after a jump the readings deny

## Symptom
Owner's 0.27.1 preprod field log (trip 18, 1 Hz, auto-pause off; aggregates only): the car parked 2 minutes at GNSS
fixes 3 m accurate, then a new segment of 14 fixes pulling out at 1.1-2 m/s (accuracy growing 3.7 -> 16.7 m), a fix 43 m
north 1 s later reading 2.2 m/s, and the drive going on from there. The drawn departure began 60 m from those 14 fixes,
on the road, and the 50 m exit from the car park was not drawn.

## Location
New `stats/smoothing/StartJumps.kt`, called from `RobustTrackSmoother.splits`.

## Why it matters
One run held both sides of a step the receiver's own speed denies; the Doppler constraint forbade the line to cover both,
and the robust reweighting kept the side with the most fixes, the hundreds of the drive, giving up the start.
`KinematicJumps` does not apply (no return, and its accuracy gate is 3x the 16 m accuracies).

## Attempts
- 2026-11-11: cut the run at such a step within 30 s of any segment or run start, the fixes after it staying off: the
  departure was right, but the bench's trip starts moved (a holdout 1 Hz walk whose first fixes are the wrong side, drawn
  still 49 -> 123 m, rendered cross p95 13 -> 41 m; the synthetic run-end jumps of a stop +0.2 / +1.0 % distance).
  Restricted to a segment that starts where the previous one ended (a departure from a known stop): a night segment at
  home opening on one network fix 144 m off, then GNSS fixes, was cut there and credited 41 m (and 60 m at 06:34 on two
  fixes without speed). Restricted further to a start of 5 or more fixes all with a speed reading. Last, the bench's
  FLP-like car driving away under a frozen still Doppler (readings of 0 bound nothing) was cut and lost 2 points of
  moving time (-1.74 -> -3.74 %): both ends of the step must read a confident move.
- Not taken: demoting only the jump fix (the fixes after it, 16-17 m accurate, agree with it and with the road: the start
  still loses).

## Fix
`StartJumps.cuts`: both ends of the step read a confident move (0.5 m/s or more, over the speed accuracy), the step is
longer than 30 m and than the faster reading times the step plus the hypot of the two accuracies, it lies within 30 s of
the first fix of a segment that starts within max(15 m, hypot of accuracies) of where the previous segment ended, after 5
or more fixes with a reading, and the next fixes (up to 5 within 30 s, 2 at least, in the run) stay farther than half the
jump. Each side is smoothed on its own, joined straight (`StartJumpsTest`).

## Recurrences

## Links
ADR 0006, addendum 2026-11-11; `recording/2026-10-12-needles-at-breaks.md` (run-end jumps).
