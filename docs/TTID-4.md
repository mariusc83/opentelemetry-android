# TTID-4 Resolve time to initial display

The main-thread launch coordinator resolves one internal measurement per eligible launch.
It carries the original start through a routing Activity that disappears before drawing.
The first valid draw supplies the duration endpoint and epoch timestamp.

- The first eligible creation opens cold within 10 seconds of process start, inclusive.
  It opens warm if the estimate is missing or out of range. Later independent launches
  open warm once the live eligible Activity set empties.
- One pending launch owns the frozen start, classification, candidate subscriptions,
  and deadline. Candidate tokens make stale or duplicate deliveries inert. An abandoned
  router can hand its pending start to the next eligible Activity.
- The coordinator rejects negative durations and expires a launch past 60 seconds.
  Exactly 60 seconds is valid. Expiry and shutdown invalidate tokens and request
  cancellation. The draw observer can remove listeners on a later main-queue turn.
- The next eligible creation consumes the rotation marker. Same-component recreation
  suppresses a new launch in that case. Interleaving can defeat that heuristic.

The coordinator tests cover routing, classification, timing, expiry and lifecycle.
The [shared design](https://chatgpt.com/space/page_4b9ad776f8ac81919fc7bf44f44505a8)
covers the later increments for event encoding, real installation and export.
