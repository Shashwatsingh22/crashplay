# 01 — Problem Statement & Product Vision

## 1. The Real-World Pain Point (Generic Example)

Consider a common debugging scenario in an e-commerce backend service (`checkout-api`):

- **Call Chain:** `OrderBillingService` → `processPendingInvoices()` → `generateOrderInvoice(order)`
- **Symptom (Production Exception):** `NullPointerException` at **Line 175** when calling `primaryDiscount!!.applyTo(invoice)`.
- **Deceptive Surface Code:** Reading the code around Line 175 looks completely valid.
- **Hidden Root Cause (55 lines earlier):**
  1. At **Line 120**, the code assigns:
     ```kotlin
     this.lookupIds = listOf(order.shippingAddress!!.id!!)
     ```
     when the business logic actually intended `this.billingProfileIds`.
  2. At **Line 135**, an internal repository/DB method `discountRepository.findActiveDiscounts(this.lookupIds, order.tierId)` is invoked using that state.
  3. Because the wrong IDs were passed to `findActiveDiscounts(...)` (shipping address ID instead of billing profile IDs), the query returned **wrong/empty rows** (`[]`).
  4. At **Line 152**, `val primaryDiscount = discounts.firstOrNull()` evaluated to `null`.
  5. At **Line 175**, dereferencing `primaryDiscount` threw the `NullPointerException`.

### Why Traditional Tools Failed Here

| Tool Type | What Happened in This Case | Why It Still Took Hours |
| :--- | :--- | :--- |
| **Error Trackers (Sentry / Crashlytics)** | Showed `NullPointerException at line 175` and a stack trace. | Did **not** capture what `findActiveDiscounts()` returned, what `this.lookupIds` contained at line 120, or the full input `order` object. |
| **Application Logs** | Showed an error log or HTTP 500. | Adding `logger.info(...)` around line 120 and 152 requires a code change, PR review, CI/CD build, and redeploy—and waiting for the bug to happen again. |
| **Manual Local Reproduction** | Developers had to extract production order & discount rows for that customer, sanitize/mock them into local DB, and re-run the service. | Extremely slow (hours of DBA/dev time), fragile, and often blocked in production due to PII/compliance rules. |

---

## 2. Core Problem Statement

> **Backend engineers lose hours or days debugging production exceptions not because the stack trace is missing, but because the *causal execution state*—method arguments, mutable object fields (`this`), and internal dependency return values (SQL queries, HTTP/gRPC calls)—disappears the instant the exception unwinds the stack.**

Furthermore, even when logs capture a few values, developers cannot **re-execute the failing method** on demand with the exact production data and step through it in a debugger or verify a proposed code fix immediately.

---

## 3. Product Vision & Requirements

Build a **Production Replay Debugger** that combines **exception-triggered observability** with **deterministic method-level record-and-replay**:

1. **Zero-Config / Low-Overhead Recording in Production:**
   - Continuously buffer execution checkpoints (method inputs, `this` snapshots, internal DB/API call inputs & outputs, and local variable checkpoints) **in memory only** for the active request/task.
   - If the request succeeds, discard the buffer immediately (zero storage cost, minimal latency).
2. **Rich Crash Snapshot Persistence:**
   - When an exception occurs (e.g., Line 175 NPE), asynchronously persist the **entire pre-crash execution timeline** leading up to Line 175 (including Line 120 state and `findActiveDiscounts()` query parameters + returned rows) to a secure backend database.
   - Automatically mask/redact PII and sensitive fields *before* leaving the production runtime.
3. **1-Click Deterministic Re-Execution ("Live on the Fly" & Local IDE):**
   - **Replay As-Is:** Re-run `generateOrderInvoice` in an isolated sandbox or developer IDE using the exact recorded inputs and stubbed internal calls (`findActiveDiscounts()`), allowing the developer to attach a debugger, step through lines 120 → 152 → 175, and inspect every variable.
   - **Edit & Re-Run (Fix Verification):** Allow the developer to tweak the method code (e.g., fixing `this.lookupIds` → `this.billingProfileIds`) or tweak input/stub data and re-execute immediately to verify the exception disappears.

---

## 4. Explicit Non-Goals (Scope Guardrails for v1)

To keep the product feasible for production workloads, v1 explicitly does **NOT** try to:
- Record every CPU instruction or bytecode opcode continuously across all threads (full OS/VM Time-Travel Debugging like `rr` or `Chronon`).
- Execute unguarded writes against the live production database during a debug replay (replays must always stub side effects or run read-only/sandboxed).
- Automatically replay non-deterministic multi-threaded race conditions across unrelated background threads (v1 targets request/task-scoped causal execution).
