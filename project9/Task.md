### Project 9: Bounded, Racing API Aggregator

**Concepts:** `Semaphore` (concurrency limiting), `select {}` for racing coroutines, `async(start = LAZY)`, `NonCancellable` cleanup, `supervisorScope` for partial failure.

**Description:** Build an aggregator for a rate-limited API world. All outgoing calls share one budget of N concurrent requests. The aggregator does two jobs against that budget:

1. **Bulk fetch (bounded fan-out).** Query a *dynamic* list of independent sources (e.g. 20 simulated endpoints). All 20 coroutines start immediately, but a `Semaphore(N)` lets only N of them make their call at a time. Log, per source, when it requested a permit, when it got one, and when it finished, so the difference between waiting and running is visible.

2. **Critical value (redundant mirrors).** For one value (e.g. "current price") there are 3 mirror endpoints that return the same kind of data at different speeds. Querying 3 mirrors to get 1 answer is a deliberate trade: lower latency in exchange for extra calls from the same budget. Mirror calls therefore go through the same semaphore. Resolve the value in two modes:
    - **Race:** use `select {}` to take the first mirror that responds, then cancel the other two.
    - **Quorum:** wait for the first 2 of 3 successful responses and cancel the third.

   Create the mirror calls with `async(start = LAZY)` so the aggregator controls exactly when each one starts. (Decide what you want to do with that control, for example starting all three together or delaying the second and third.)

**Failure and cleanup rules:**
- Wrap everything in `supervisorScope`. A source (or mirror) that fails must not take down the others, and a failed source is reported as a failure.
- A mirror cancelled by the race is not a failure. The report must distinguish *succeeded*, *failed* and *cancelled*.
- Every mirror call opens a simulated connection and closes it in a `finally` block that itself takes time (a `delay`). Use `withContext(NonCancellable)` so the close always completes, even for cancelled losers.
- Start the race from the top level, never from inside a coroutine that already holds a permit (otherwise permits can deadlock).

**Deliverable:** CLI app that:
- Fans out to 20 sources with a configurable concurrency cap
- Logs permit wait time and run time per source
- Demonstrates the race and the quorum (winners resolve, losers get cancelled and their cleanup log appears)
- Produces a combined report with timing showing:
    - (a) how the semaphore cap affected total wall-clock time (e.g. N = 1, 5, 20)
    - (b) how much faster the race and the quorum were than waiting for all 3 mirrors
    - (c) what the extra mirror calls cost the other sources (their permit wait with and without the race)

**Stretch goal:** Make the semaphore permit count adjustable at runtime (e.g. simulate an API telling you to back off by shrinking the permit pool) and watch in-flight calls respect the new limit.

**Resume value:** Bounded fan-out and race-with-cancellation are things a lot of mid-level devs *haven't* built by hand, since they usually reach for a library. Understanding the latency-versus-load trade-off behind redundant requests is a real differentiator over "I called five things with async."