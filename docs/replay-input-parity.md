# Offline replay and input comparison

Run `./gradlew regressionReplayInputParityTest` with the project's JavaFX-enabled
JDK 17. The task also runs under `regressionTest`. It uses an in-memory 7-key
chart, temporary gzip `.brd` files, an inert audio driver and offline IR score
objects. It never opens a player profile or connects to an IR service.

The test sends ten logical keyboard, controller and mouse-scratch edges into
the input processor. It checks their order, microsecond times and 37 ms margin
in the key log. It also checks a fresh compressed round trip and reads fixed
legacy and compressed payloads through `PlayDataAccessor.readReplayFile`.
It then runs the replay judgment loop synchronously on the same ten time steps.

The legacy case uses millisecond timestamps and omits the FIFO assignments.
A press and release in one step retain only the last state. The LN, CN and HCN
cases preserve all queued edges, including the simultaneous chord and tap.
The chart uses TOTAL 84 so each recovery stays below the gauge cap and the HCN
hold tick remains observable.

## Reading a failure

`test/resources/play/replay-input-5ab208b6.txt` records results for the original
engine at `5ab208b6`. Compare each path with its own reference. For each case,
`steps` lists passed notes, current combo and gauge at each tick. Each entry in
`presses` gives the lane, press time, release time, judgment and signed timing
offset in microseconds. The remaining fields cover the judgment sequence and
offline IR scoring fields. `early/late` pairs follow the six judgment ranks in
score order. Review any mismatch against the original engine before changing
the reference.

The test starts after physical device translation. Scheduling jitter, acoustic
latency, skin rendering and network submission require separate checks.
