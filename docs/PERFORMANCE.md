# Performance
Measured once, locally, on 2026-12-24. These numbers describe **only** the machine, data size and configuration below. They are not a capacity promise and have not been repeated on production-like hardware, over a network, or with the Docker images.

## How to repeat
`scripts/perf/perf.py` (standard library Python) signs in, creates its own `PERF-*` items, opening stock, a till and a shift, then times typical operations. It **writes real rows**, so run it only against a throwaway or demo database.
```
PERF_BASE_URL=http://127.0.0.1:8080 PERF_USER=owner PERF_PASSWORD=... python3 scripts/perf/perf.py --items 5000 --sales 4000 --workers 4
```

## Environment of the run below
Linux sandbox with 2 CPU cores and about 8 GB RAM, shared with everything else running there. Java 21 (OpenJDK), PostgreSQL 16 on the same machine, backend started with the demo profile, load generator on the same machine (so it competes for the same two cores). Backend startup with demo data: 7.5 s (one observation).

Data at the end of the run: 5,236 product variants, 13,810 stock ledger rows, 4,416 sales.

## Results (latency in ms, requests per second; 0 errors in every row)
| Operation | Workers | p50 | p95 | p99 | max | req/s |
|---|---|---|---|---|---|---|
| Barcode lookup | 1 | 3.1 | 5.4 | 8.2 | 11.2 | 298 |
| Barcode lookup | 4 | 4.9 | 8.8 | 10.7 | 12.3 | 750 |
| Sale, 2 lines, cash (2,000 sales) | 1 | 10.5 | 15.0 | 20.3 | 29.3 | 93 |
| Sale, 2 lines, cash (2,000 sales) | 4 | 25.0 | 70.0 | 107.8 | 313.8 | 129 |
| Sale, same hot item (100 sales) | 4 | 21.6 | 53.3 | 75.2 | 78.0 | 155 |
| Stock list, 50 rows | 1 | 25.2 | 35.8 | 37.7 | 40.1 | 39 |
| Stock search | 1 | 25.2 | 32.3 | 36.1 | 41.6 | 39 |
| Invoice list, 25 rows | 1 | 3.7 | 11.1 | 14.8 | 20.0 | 208 |
| Product list, 25 rows | 1 | 3.8 | 7.6 | 8.1 | 9.8 | 233 |

A smaller run (200 items, 200 sales) gave similar shapes: stock list p50 5.0 ms, so the stock list slows roughly with catalogue size (about 25 ms at 5,000 variants).

## What these numbers do and do not say
- A single till doing back-to-back sales completes a sale in about 10 ms server-side here; that is far inside what a shop counter needs. The real counter also waits on scanning, printing and the cashier.
- Selling the same item concurrently showed no errors and no oversell; the stock check is covered by the integration tests, not by this script.
- The 4-worker sale rows are slower per request than 1 worker because the two cores are shared with the database and the load generator; total throughput still rose. Do not read it as a scaling curve.
- Not measured: reports and GST registers on large histories, the label/PDF generation, the offline sync of many queued sales, memory use over time, behaviour over a real network, Docker images, many simultaneous browsers, and anything on Windows.
- The stock list does a full count and scans per request; at tens of thousands of variants it would need a closer look (and an index review) before anyone relies on it. That is a hypothesis from the trend above, not a measured result.
