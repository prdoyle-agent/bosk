# Flush surface experiment

Parked while we add the routine-events requirement to the discussion.

## What this branch does

The binary policy: layer 2 retries only when it can rebuild the driver's view.
A transient flush failure is surfaced as `RetryableFlushException`; a timeout, a content change, or an oplog loss reloads and retries.
In the shared wrapper, the false branch of `mustDisconnectOnFailure` rethrows instead of calling `waitAndRetry`.

## What we learned

- The policy reads well and the diff is small, but it surfaces user-visible failures for routine events such as a primary step-down. The failover test now accepts a retryable failure, which is exactly the behaviour the routine-events requirement forbids.
- The unchecked `rethrow` helper exists only because the shared wrapper declares generic checked exceptions. That is a sign that the flush policy should live in its own method, where the checked exceptions are concrete.

## Parked next idea

Separate flush from the shared wrapper:

- `doRetryableDriverOperation` returns to "any failure disconnects", with no predicate and no write-attempt question.
- A dedicated flush method owns its policy, its deadline, and its retry and surface decisions.
- Then the routine-events requirement can be met by retrying within the flush's own budget, or by treating step-down errors as routine, without adding a generic predicate to every operation.
