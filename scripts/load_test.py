#!/usr/bin/env python3
"""Standalone concurrency & idempotency load test against a running SEPA Ledger stack.

Uses only the Python standard library (zero external dependencies).
"""

from __future__ import annotations

import argparse
import concurrent.futures
import json
import time
import urllib.error
import urllib.request
import uuid


def http_json(url: str, method: str = "GET", body: dict | None = None, headers: dict | None = None) -> tuple[int, dict, dict]:
    req_headers = {"Content-Type": "application/json", **(headers or {})}
    data = json.dumps(body).encode("utf-8") if body is not None else None
    req = urllib.request.Request(url, data=data, headers=req_headers, method=method)
    try:
        with urllib.request.urlopen(req, timeout=10) as resp:
            raw = resp.read().decode("utf-8")
            return resp.status, (json.loads(raw) if raw else {}), dict(resp.headers.items())
    except urllib.error.HTTPError as err:
        raw = err.read().decode("utf-8")
        return err.code, (json.loads(raw) if raw else {}), dict(err.headers.items())


def percentile(values: list[float], p: int) -> float:
    if not values:
        return 0.0
    ordered = sorted(values)
    idx = max(0, min(len(ordered) - 1, int(round((p / 100.0) * (len(ordered) - 1)))))
    return ordered[idx]


def main() -> None:
    parser = argparse.ArgumentParser(description="Benchmark a running SEPA Ledger API")
    parser.add_argument("--base-url", default="http://localhost:8080")
    parser.add_argument("--requests", type=int, default=40)
    parser.add_argument("--concurrency", type=int, default=8)
    args = parser.parse_args()

    _, tok_emp, _ = http_json(
        f"{args.base_url}/api/v1/auth/dev-token",
        method="POST",
        body={"tenantSlug": "acme-gmbh", "userId": "alice@acme.de", "roles": ["EMPLOYEE"]},
    )
    emp_headers = {"Authorization": f"Bearer {tok_emp['accessToken']}"}

    _, accounts, _ = http_json(f"{args.base_url}/api/v1/accounts", headers=emp_headers)
    operating_id = next(a["id"] for a in accounts if a["type"] == "OPERATING")

    keys = [f"load-{i}-{uuid.uuid4()}" for i in range(args.requests)]
    payloads = [
        {
            "sourceAccountId": operating_id,
            "beneficiaryName": f"Load Vendor {i}",
            "beneficiaryIban": "DE89370400440532013000",
            "amount": 10.00,
            "currency": "EUR",
            "remittanceInfo": f"LOAD-{i}",
        }
        for i in range(args.requests)
    ]

    def send(idx: int) -> tuple[int, float, bool]:
        t0 = time.perf_counter()
        status, _, resp_headers = http_json(
            f"{args.base_url}/api/v1/transfers",
            method="POST",
            body=payloads[idx],
            headers={**emp_headers, "Idempotency-Key": keys[idx]},
        )
        elapsed_ms = (time.perf_counter() - t0) * 1000.0
        replayed = resp_headers.get("X-Idempotency-Replayed", "").lower() == "true"
        return status, elapsed_ms, replayed

    start = time.perf_counter()
    with concurrent.futures.ThreadPoolExecutor(max_workers=args.concurrency) as pool:
        first_pass = list(pool.map(send, range(args.requests)))
    first_elapsed = time.perf_counter() - start

    start = time.perf_counter()
    with concurrent.futures.ThreadPoolExecutor(max_workers=args.concurrency) as pool:
        replay_pass = list(pool.map(send, range(args.requests)))
    replay_elapsed = time.perf_counter() - start

    _, recon, _ = http_json(f"{args.base_url}/api/v1/ledger/reconciliation", headers=emp_headers)

    print(
        f"CREATE: {args.requests} reqs in {first_elapsed:.2f}s ({args.requests / first_elapsed:.1f} req/s) "
        f"p50={percentile([x[1] for x in first_pass], 50):.1f}ms p95={percentile([x[1] for x in first_pass], 95):.1f}ms"
    )
    replays = sum(1 for x in replay_pass if x[2])
    print(
        f"REPLAY: {replays}/{args.requests} replayed in {replay_elapsed:.2f}s "
        f"({args.requests / replay_elapsed:.1f} req/s) "
        f"p50={percentile([x[1] for x in replay_pass], 50):.1f}ms p95={percentile([x[1] for x in replay_pass], 95):.1f}ms"
    )
    print(f"RECONCILIATION: balanced={recon['balanced']} debits={recon['totalDebits']} credits={recon['totalCredits']}")


if __name__ == "__main__":
    main()
