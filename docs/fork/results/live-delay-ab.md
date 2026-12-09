# Live delay A/B: `new_client_behind_seconds` (todo 67)

**Decision: keep `proxy_settings.new_client_behind_seconds` at 30.** The 8 s window never ran, so there is no evidence for 8 s. The owner chose to ship without the A/B. The setting stays at 30, and the sampler's settings column shows 30 in all 24 rows.

## What was done

- A read-only sampler (`grainwave-gateway/ab/sample.sh`, procedure in `grainwave-gateway/ab/README.md` in the separate `ccoggle-ui/grainwave-gateway` repo) ran on the Dispatcharr host every 5 minutes.
- Samples ran from 2026-12-07T04:35:57Z to 2026-12-07T06:30:01Z. The cron was then removed. The removal time is not in the files, so that part rests on the owner's report.
- Data in `docs/fork/results/live-delay-baseline-samples.csv`:
  - 24 rows, all at `new_client_behind_seconds` = 30.
  - All 24 status values are `ok`.
  - Total clients per sample ranged from 0 to 2. Active channels ranged from 0 to 2.
  - Six samples had at least one active channel. Eighteen samples had 0 total clients.
  - Total log events: 27.
- The 8 s window was not run. Its baseline comparison was never made.

## Why there is no 8 s window

Traffic was too low to compare two settings.

The README rate is total log events divided by the sum of `total_clients * 5/60` across samples:

```text
events per active stream-hour = 27 / (12 * 5/60) = 27 / 1.0 = 27 per client-hour
```

- The denominator is 12 client-samples at 5 minutes each, or 1.0 client-hour in total. That is 1 hour of exposure over about 1 h 54 min of sampling.
- The zero-denominator rule does not apply, because the sum is above zero. The rate is defined, but it rests on about one client-hour, so one more or fewer event would move it a lot.
- All 27 events fell in samples where the sampler counted 0 total clients. The formula counts events against client exposure at the sample instants. Those events happened while the sampler saw no clients, so the rate does not measure exposure cleanly. Treat 27 per client-hour as a description of this window, not a baseline.
- A stall comparison between 30 and 8 s at this volume would not be meaningful.

The sampler measured only the baseline at 30 s. It does not show any effect of 8 s.

## How to run it later

1. Install the sampler per `grainwave-gateway/ab/README.md` (in `ccoggle-ui/grainwave-gateway`), and add the cron entry. Confirm the admin key is accepted on the stats route first.
2. Collect a baseline at 30 s over a period with real viewing, and compute the rate with the README formula. Report any interval with missing counts rather than treating it as zero.
3. Change the value to 8 through the database `proxy_settings` row after taking a database backup.
4. Sample at 8 s over a comparable time of week.
5. Keep 8 only if events per active stream-hour is at or below the 30 s baseline and no TiviMate or Jellyfin user reports a problem. Otherwise restore 30 at once.
6. Remove the cron when done.

## Source files

- `docs/fork/results/live-delay-baseline-samples.csv`
- `grainwave-gateway/ab/sample.sh`, `grainwave-gateway/ab/README.md` (in `ccoggle-ui/grainwave-gateway`)
