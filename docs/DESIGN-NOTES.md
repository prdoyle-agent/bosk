# Design notes

This document records design directions and deferred ideas that are worth remembering
but are not yet part of the design or the roadmap.
It is deliberately informal: the point is to capture the idea and its motivation
so we can pick it up later, not to specify it in full.

## BoskDriver: designing the interface around queueing

We've long had a vague idea that `BoskDriver` should be designed to support queueing.
In that design, submitting an update would not report synchronous success;
the only failure reported at submission time would be one that is doomed regardless
of the database state, such as an update that is malformed for the state tree layout.
This is consistent with the contract as it already stands:
updates are applied asynchronously and may be silently ignored
when the state tree makes them impossible to apply.
See the [User's Guide](USERS.md#replacement) for the asynchronous update semantics,
and the footnote explaining why drivers are allowed to queue updates.

A newly apparent motivation for this is **batching**.
When a database is overloaded, one effective remedy is to batch updates,
which amortizes the fixed cost of each update (network round trips, transactions,
index maintenance, and so on) and so makes each update cheaper for the database.
Queueing and batching are the same mechanism serving different ends:
a driver that queues can accumulate submissions and hand them to the database as one batch,
which bounds the load an application places on the database even when submissions arrive faster
than the database can apply them.
