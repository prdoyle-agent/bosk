# example-control

A prototype of the control model discussed in
[issue #600](https://github.com/boskworks/bosk/issues/600): one Bosk replica set controlling a
Bosk-based external service through a maintenance-shaped API.

This is a model, not a production implementation. The external service is in-process rather than
HTTP, and the controller cluster uses `ReplicaSet`. The external service is deliberately backed by
an in-memory driver, so its `202` is not a durability guarantee; `MongoDriver` has its own
durability contract. The point is to exercise the control loop and find where the model is
incomplete, not to test persistence.

Run it with:

```bash
./gradlew :example-control:test
```

## Shape

- **Controller cluster**: three `Bosk` replicas in a `ReplicaSet`. The desired state is a
  `Catalog<DesiredEntry>`. A hook on `/desired/-id-` enqueues the changed resource; the hook does no
  external I/O.
- **Fast pass**: `Controller.drain()` handles only the resources the replica owns according to
  deterministic HRW ownership.
- **Fallback**: `Controller.sweep(now)` runs a deterministic schedule: candidates rotate in slots
  within a round, and the round window doubles between rounds. The same node reappears each round.
- **External service**: a separate `Bosk<ExternalState>`, exposed through `MaintenanceApi`, which
  mirrors the `bosk-spring-boot` maintenance endpoints: path-addressed `GET`, conditional `PUT` with
  `If-Match`, and `202 Accepted` whether or not the precondition matched.
- **Client**: `MaintenanceClient` adapts the maintenance API to `ExternalSystem`, confirming every
  write with a read. Reads are plain by default; from the third consecutive failed attempt, the
  controller uses a get-with-flush.

## Reads and flushes

A plain `GET` is safe for correctness. The conditional `PUT` is evaluated at the authoritative
store, and a lagging read only under-reports the resource's revision. So a stale read can cause a
failed conditional write or a safe skip, but not a wrong write.

For the same reason, a flush is not needed on every read. The reconciler uses plain reads for the
first two attempts, then switches to a get-with-flush for the third and subsequent attempts. That
keeps normal operation flush-free while escaping a read view that is persistently stale. The flush
is a liveness device, not a correctness device.

There is no independent flush operation: the maintenance API's flush is a `GET` with
`Cache-Control: no-cache`, which flushes and reads on the same serving replica. A separate flush
followed by a plain GET could be load-balanced to different replicas.

## What the tests demonstrate

- A desired-state change converges through hook, queue, owner-gated reconciler, and external write.
- Exactly one replica writes each changed resource.
- An update enqueues only the resource whose desired state changed.
- A controller that is behind an already-advanced resource cannot revert it: read-before-write
  skips, and the conditional PUT would fail at the service.
- A failed read does not trigger a write.
- A failed owner is repaired by the fallback schedule.
- A write that lands but whose response is lost converges without a duplicate write.
- The third consecutive attempt uses a get-with-flush; the first two use plain reads.
- The maintenance API returns `202` on a failed precondition, so the client must re-read to learn
  the conditional outcome.

## Shortcomings found

1. **The desired-state ingress needs its own fence.** The external resource is protected by
   read-before-write and equality CAS, but the controller's own desired state was not. An
   out-of-order HTTP `PUT` can regress the setpoint. The prototype therefore makes `putDesired`
   take the expected revision, enforces forward-only revisions, and submits a conditional
   replacement. The design's `Node.put` delegates forward-only to the caller; the controller's HTTP
   ingress is a caller and must enforce it.

2. **A stale controller can advance a resource that is also behind to a superseded setpoint.** The
   test `laggingControllerCanTemporarilyApplyOlderDesiredStateToLaggingResource` shows the resource
   moving from revision 0 to the stale revision 1 while the current desired revision is 2, then
   being advanced to 2. This is a valid catch-up under eventual convergence, not a regression of an
   already-advanced resource. It only matters if intermediate setpoints are unsafe to apply or if
   the model must never expose a superseded setpoint; under realistic network lag that stronger
   requirement is not generally achievable without controller freshness, a single writer, or a
   parent-epoch rule.

3. **`202` does not report the conditional outcome.** With `MongoDriver`, a `202` means the submitted
   write is durable; with this in-memory service it is not. In either case, `202` does not say
   whether the precondition matched. The client therefore confirms with a read, which costs an extra
   round trip; if that read fails, the outcome is unknown until the next attempt. A lost response is
   resolved the same way: by reading, not by assuming success. An outcome-reporting response would
   remove the confirmation read and distinguish a lost race from a lost response.

4. **The fallback sweep is bounded in network attempts but not in CPU.** Every replica computes a
   schedule slot for every resource on every tick, so the work is `O(replicas × resources)` even
   though only one replica acts per resource. Sharding the sweep or having each replica consider
   only a deterministic subset would be needed at scale.

5. **Liveness is static.** The prototype initializes member heartbeats and never updates them. The
   design's D10 preference for written liveness (so ownership is a pure function of the snapshot) is
   not implemented.

6. **There is no convergence status in Bosk.** The controller does not write an observed/confirmed
   revision back to its tree, so a client cannot ask the control plane whether a resource has
   converged. It can only poll the external service.

7. **Deletion and GC are absent.** The parameterized hook ignores a deleted entry because it has no
   value to enqueue. The model still needs explicit deletion semantics: ownership markers, a GC
   pass, and a decision about whether absence means "leave alone" or "delete".

8. **The per-resource worker is missing.** `drain()` handles resources sequentially on one thread.
   The design calls for per-resource serialization without blocking the apply path; the prototype
   only demonstrates the enqueue/offload boundary.

9. **The target-side revision is not monotonic by construction.** The external service stores the
   revision the controller sends. A target-side rule that rejects older revisions would prevent
   regression of an already-advanced resource, but it does not prevent the catch-up case above. The
   ordered-revision primitive remains an open design question.

10. **The controller's desired-state CAS is silent.** `putDesired` returns true when its
    preconditions pass, but a racing writer can still turn the conditional replacement into a
    no-op. A confirmation read would make the return value truthful.
