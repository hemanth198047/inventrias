#!/usr/bin/env python3
"""
Local performance probe for the retail platform. Standard library only.

It signs in, creates its own test till, shift, items and opening stock (named PERF-*), then times a few typical operations and prints
latency percentiles and throughput. It writes real rows (items, stock movements, sales) to whatever backend it points at, so run it ONLY
against a throwaway or demo database, never against a shop's live data.

  PERF_BASE_URL=http://127.0.0.1:8080 PERF_USER=owner PERF_PASSWORD=... python3 scripts/perf/perf.py [--items 500] [--sales 400] [--workers 4]

The numbers describe only the machine, data size and configuration they were taken on. They are not a capacity promise.
"""
import argparse, http.cookiejar, json, os, platform, statistics, sys, threading, time, urllib.error, urllib.request, uuid
from concurrent.futures import ThreadPoolExecutor

BASE = os.environ.get("PERF_BASE_URL", "http://127.0.0.1:8080").rstrip("/")
jar = http.cookiejar.CookieJar()
opener = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(jar))

def xsrf():
    for c in jar:
        if c.name == "XSRF-TOKEN": return c.value
    return None

def call(method, path, body=None, timeout=60):
    data = None if body is None else json.dumps(body).encode()
    req = urllib.request.Request(BASE + path, data=data, method=method, headers={"Content-Type": "application/json", "Accept": "application/json"})
    if method != "GET" and xsrf(): req.add_header("X-XSRF-TOKEN", xsrf())
    t = time.perf_counter()
    try:
        with opener.open(req, timeout=timeout) as r: raw = r.read(); code = r.status
    except urllib.error.HTTPError as e: raw = e.read(); code = e.code
    dt = (time.perf_counter() - t) * 1000
    try: parsed = json.loads(raw) if raw else None
    except ValueError: parsed = None
    return code, parsed, dt

def must(method, path, body=None):
    code, data, _ = call(method, path, body)
    if code >= 300: sys.exit(f"{method} {path} -> {code} {data}")
    return data

def pct(xs, p):
    xs = sorted(xs); k = min(len(xs) - 1, max(0, round(p / 100 * (len(xs) - 1)))); return xs[k]

def report(name, times, errors, wall, workers=1):
    ok = len(times)
    if not ok: print(f"{name:<34} no successful calls, {errors} errors"); return
    print(f"{name:<34} n={ok:<5} err={errors:<3} workers={workers:<2} p50={pct(times,50):7.1f} ms  p95={pct(times,95):7.1f} ms  p99={pct(times,99):7.1f} ms  max={max(times):7.1f} ms  {ok / wall:7.1f} req/s")

def run_parallel(name, jobs, workers):
    times, errors, lock = [], 0, threading.Lock()
    def one(job):
        nonlocal errors
        code, _, dt = job()
        with lock:
            if code < 300: times.append(dt)
            else: errors += 1
    t0 = time.perf_counter()
    with ThreadPoolExecutor(max_workers=workers) as ex: list(ex.map(one, jobs))
    report(name, times, errors, time.perf_counter() - t0, workers)

def main():
    ap = argparse.ArgumentParser(); ap.add_argument("--items", type=int, default=500); ap.add_argument("--sales", type=int, default=400); ap.add_argument("--workers", type=int, default=4)
    a = ap.parse_args()
    pw = os.environ.get("PERF_PASSWORD") or sys.exit("Set PERF_PASSWORD (and optionally PERF_USER, PERF_BASE_URL).")
    call("GET", "/api/auth/csrf"); must("POST", "/api/auth/login", {"username": os.environ.get("PERF_USER", "owner"), "password": pw})
    print(f"target {BASE} | client: {platform.platform()} | cpus (this host): {os.cpu_count()}")
    sfx = uuid.uuid4().hex[:6].upper()
    loc = must("GET", "/api/locations")[0]["id"]
    till = must("POST", "/api/sales/tills", {"locationId": loc, "code": "PF" + sfx, "name": "Perf till"})["id"]
    shift = must("POST", "/api/sales/shifts", {"tillId": till, "openingFloat": "0.00"})["id"]
    tax = must("GET", "/api/catalogue/tax-classes")[0]["id"]

    t0 = time.perf_counter(); variants = []
    def mk(i):
        sku = f"PERF-{sfx}-{i:05d}"
        p = must("POST", "/api/catalogue/products", {"name": f"Perf item {i}", "itemType": "STOCKED", "trackingMode": "NONE", "baseUom": "PCS", "taxClassId": tax,
            "variants": [{"sku": sku, "standardMrp": "100", "standardSellingPrice": "100", "isDefault": True, "barcodes": [{"code": f"PF{sfx}{i:05d}", "origin": "SUPPLIER_ASSIGNED", "symbology": "CODE128"}]}]})
        must("POST", f"/api/catalogue/products/{p['id']}/lifecycle", {"to": "ACTIVE", "version": p["version"]})
        vid = p["variants"][0]["id"]
        must("POST", "/api/inventory/movements", {"locationId": loc, "variantId": vid, "type": "OPENING", "quantity": "100000", "unitCost": "60"})
        return vid, f"PF{sfx}{i:05d}"
    with ThreadPoolExecutor(max_workers=a.workers) as ex: variants = list(ex.map(mk, range(a.items)))
    print(f"setup: {a.items} items with opening stock created in {time.perf_counter() - t0:.1f} s ({a.items / (time.perf_counter() - t0):.1f} items/s)\n")

    codes = [c for _, c in variants]
    for w in (1, a.workers):
        run_parallel("barcode lookup", [lambda c=codes[i % len(codes)]: call("GET", f"/api/catalogue/lookup?code={c}") for i in range(300)], w)
    for w in (1, a.workers):
        def sale(i):
            v1, v2 = variants[(i * 7) % len(variants)][0], variants[(i * 13 + 1) % len(variants)][0]
            return call("POST", "/api/sales/invoices", {"shiftId": shift, "idempotencyKey": f"perf-{sfx}-{w}-{i}", "lines": [{"variantId": v1, "quantity": "1"}, {"variantId": v2, "quantity": "2"}],
                                                        "payments": [{"method": "CASH", "amount": "300.00"}]})
        run_parallel("sale: 2 lines, cash", [lambda i=i: sale(i) for i in range(a.sales // 2)], w)
    hot = variants[0][0]
    run_parallel("sale: same hot item", [lambda i=i: call("POST", "/api/sales/invoices", {"shiftId": shift, "idempotencyKey": f"perfhot-{sfx}-{i}", "lines": [{"variantId": hot, "quantity": "1"}], "payments": [{"method": "CASH", "amount": "100.00"}]}) for i in range(100)], a.workers)
    run_parallel("stock list (50 rows)", [lambda i=i: call("GET", f"/api/inventory/stock?locationId={loc}&limit=50&offset={(i * 50) % max(1, a.items)}") for i in range(100)], 1)
    run_parallel("stock search 'Perf item 4'", [lambda: call("GET", f"/api/inventory/stock?locationId={loc}&q=Perf%20item%204") for _ in range(60)], 1)
    run_parallel("invoice list", [lambda: call("GET", "/api/sales/invoices?limit=25") for _ in range(60)], 1)
    run_parallel("product list", [lambda: call("GET", "/api/catalogue/products?limit=25") for _ in range(60)], 1)
    code, d, _ = call("GET", f"/api/sales/shifts/{shift}")
    print("\nshift totals after run:", json.dumps({k: d.get(k) for k in ("expectedCash", "cashSales", "salesCount") if d and k in d}))
    must("POST", f"/api/sales/shifts/{shift}/close", {"countedCash": d.get("expectedCash", "0") if d else "0", "note": "perf run"}) if d else None

if __name__ == "__main__": main()
