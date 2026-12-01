---
title: Rate limiting an API: token bucket vs fixed window
date: 2026-11-24
description: How one buggy client can slow an API for everyone, how to find the noisy caller, and how token buckets and shared counters keep a fair limit.
tags: apis, scaling, redis
---

## The question

An API serves hundreds of customers. One afternoon it becomes slow for all of them, and the database is close to its limit. The cause is **one** customer: a script with a bug that calls the API again and again, hundreds of times a second.

> One caller made a mistake. Why did everyone else suffer?

Because nothing in the API said "that's enough". Every request was treated as equally welcome, however many arrived.

Think of a nightclub with no doorman. Nothing is wrong with the club until one crowd walks in, and then nobody else can get to the bar.

> [!SUMMARY]
> By the end you will know:
>
> 1. What a **rate limiter** does and what the client sees when it is applied
> 2. How two common algorithms differ, and which one allows bursts
> 3. How to **diagnose** a noisy client from your access logs
> 4. Why a limiter that works on one server is wrong on five, and how to fix that

## First, what a rate limiter does

A **rate limiter** caps how many requests one caller may make in a period of time, for example 100 per minute per API key (the secret string that identifies a customer). When a caller goes over, the server does not do the work. This check must come first, before any expensive step such as a database query, or nothing is protected. The server answers **429 Too Many Requests**, and a `Retry-After` header says how long to wait, usually as a number of seconds:

```text
HTTP/1.1 429 Too Many Requests
Retry-After: 30
```

This protects everyone. A caller that misbehaves slows down only itself. It also guards sensitive endpoints, such as login, against password guessing.

## The failure: a loop with no brake

The usual causes are mundane:

- a script with a bug, or a retry loop that never stops
- a mobile app that retries instantly after an outage
- an attacker guessing passwords, or copying all your data automatically

Each looks like **a lot of traffic from one place**, and without a limit, your servers, database and [connection pools](/posts/connection-pool-exhausted/) take all of it.

```diagram
type: flow
alt: One client loops with no limit, the API does all the work, and the database nears its limit, so every customer slows down.
caption: Figure 1. One loop with no brake slows everyone.
One client loops, no limit -> API does all the work -> Database nears its limit -> Every customer gets slow !
```

## The thundering herd

A **thundering herd** is many clients acting at the same moment, like a crowd rushing into a shop when the doors open. While a service is down, a million phones fail and wait. The moment it returns, they all retry together, and the flood knocks it down again.

A 429 with a `Retry-After` header turns the extra requests away and tells each client when to come back (see pitfall 3).

## How to diagnose it

Look at who is calling. An **access log** is a file where the server writes one line per request. Here, the client address is the first field on each line, and the file was first narrowed to the time of the incident. This command counts how many lines start with each address and lists the biggest first:

```bash
awk '{print $1}' access.log | sort | uniq -c | sort -nr | head
```

```text
 412350  203.0.113.45        <- one caller far above the rest
   9120  198.51.100.7
   8870  192.0.2.19
```

A single address far above the rest, whose spike matches the slowdown, is the culprit.

One catch: if a [load balancer](/posts/sessions-jwt-and-load-balancers/) (a server that passes requests on to your servers) sits in front, every line may show the balancer's own address, and the command finds nothing useful. Count the real caller instead. The balancer usually writes it in an `X-Forwarded-For` header. An API key is even better than an address, because many users can share one address.

To confirm, look at the database. Slow queries and many active connections show where the load lands.

## Algorithm 1: fixed window (and its flaw)

Count requests in fixed periods, such as each calendar minute, and reject any above 100. It is easy, but it has a flaw at the edges. A caller can send 100 requests at 12:00:59 and 100 more at 12:01:00. That is **200 in two seconds**, and each window still sees only 100.

The demo program [RateLimitDemo.java](/code/rate-limiting-token-bucket/RateLimitDemo.java) shows it with a smaller limit, 5 per second. It sends 10 requests between 900 ms and 1,080 ms, across the edge of two windows. All **10 are allowed**, in under 200 ms.

A **sliding window** fixes this by counting the last 60 seconds from now, not the calendar minute. It is more precise but needs more bookkeeping.

## Algorithm 2: token bucket (the common choice)

Imagine a bucket that holds up to a fixed number of **tokens**. Tokens drip in at a steady rate. Each request takes one token. If the bucket is empty, the request is refused.

```pseudocode
capacity = 100;   refillPerSecond = 10

on request:
    tokens = min(capacity, tokens + secondsSinceLastRequest * refillPerSecond)
    lastRequestTime = now
    if tokens >= 1:
        tokens = tokens - 1
        allow
    else:
        reject (429)
```

```diagram
type: sequence
alt: After the bucket is empty, the next request is refused with a 429 and a Retry-After header.
caption: Figure 2. An empty bucket means a 429, not extra work.
actors: Client | API | Limiter
Client -> API: request number 101
API -> Limiter: any tokens left?
Limiter --> API: no, bucket is empty
API --> Client: 429 + Retry-After !
```

The bucket allows a **burst** of up to its capacity, a short spike of requests, then settles to the refill rate. That matches real behavior: a page loads ten API calls at once, then goes quiet. So size the capacity for real peaks like this, not for the average. A heavy call, such as a report, can take more than one token. A Java version for a single process:

```java
class TokenBucket {
    private final long capacity;
    private final double refillPerSecond;
    private double tokens;
    private long lastNanos;

    TokenBucket(long capacity, double refillPerSecond) {
        this.capacity = capacity;
        this.refillPerSecond = refillPerSecond;
        this.tokens = capacity;
        this.lastNanos = System.nanoTime();
    }

    // synchronized: one thread at a time, so two requests
    // cannot take the same token
    synchronized boolean tryAcquire() {
        long now = System.nanoTime();
        double elapsed = (now - lastNanos) / 1e9;
        tokens = Math.min(capacity,
                tokens + elapsed * refillPerSecond);
        lastNanos = now;
        if (tokens >= 1) {
            tokens -= 1;
            return true;
        }
        return false;
    }
}
```

Run with a capacity of 5 and a refill of 1 token per second, and one request every 100 ms, the demo allowed **5 requests in the first second** (the burst). In the next 3 seconds it allowed only 4, about one per second. This is real output from Java 21. The full output is in [output-java21.txt](/code/rate-limiting-token-bucket/output-java21.txt).

**Why do tokens come back with time, and not when a request ends?** A pool of connections works the other way: a connection returns when its work is done. That limits how many requests run **at the same time**, not how many arrive per second. Say each request takes 1 ms. A client in a loop finishes one, gets its slot back, and sends the next, about 1,000 per second. A pool of 5 never slows it down. A token bucket refills with time, so 10 tokens per second means at most 10 requests per second, however fast each one finishes.

Both limits are useful. The limit on simultaneous work is a bulkhead, covered in [the cascading failures post](/posts/cascading-failures-circuit-breaker/).

Keep one bucket per caller, for example in a map keyed by API key. That map grows with every new caller, so remove buckets that have gone idle. A well-tested library, such as Bucket4j, saves you from writing this yourself.

## The catch: many servers

That class lives in one process. With five servers behind a load balancer, each has its own buckets, so a caller is allowed up to five times the limit, depending on where its requests land. The limit you meant is not the limit you get. In the demo, a limit of 5 with 3 servers and one bucket each **allowed all 15** requests. One shared bucket allowed 5.

The fix is a bucket that all servers **share**. A common place for it is Redis, a fast data store that keeps its data in memory. Keep the token count and the last refill time there, and let every server take its token from that one bucket.

Taking a token is three steps: read the count, subtract one, write it back. If two servers do this at the same moment, both read 1 token and both take it. This is the [check-then-act race](/posts/race-condition-check-then-act/). Do the three steps as one **atomic** operation (one step that cannot be split). In Redis, you can do that with a small Lua script, a short program that Redis runs as one unit. Or use a library that already does it.

The alternative is to apply the limit **once, at the front door**. A **gateway** is a server in front of your servers, and every request passes through it. Many gateways have rate limiting built in, such as Nginx (`limit_req`), Spring Cloud Gateway and the cloud providers' API gateways. There is then a single place to count.

## When the fix goes wrong

Three pitfalls are worth a closer look, because the limiter looks correct until real traffic arrives.

**1. Limiting by IP address only.** An IP address is easy to read from every request, so people use it as the key. But many users can share one address, such as everyone in an office. If 2,000 staff share one address and the limit is 100 requests a minute, they all get blocked together. An attacker with 1,000 addresses gets 100,000 requests a minute and never meets the limit.

**What to do instead:** use an API key or an account as the key whenever the caller is known. Keep the IP address for unknown callers, such as a login page. Behind a load balancer, never trust an address header that comes straight from the client, because clients can fake it.

**2. The limiter store goes down.** When the limit lives in a shared store such as Redis, every request asks it first. If the store is down, the limiter has two choices. **Fail open** means allow everything, so you risk overload. **Fail closed** means block everything, so you cause an outage.

Many teams never choose. The call throws an error, nobody catches it, and every request returns a server error. That is failing closed by accident: your protection took the site down.

**What to do instead:** choose on purpose, and put a short timeout on the limiter call, so a slow store does not slow every request. For most APIs, fail open for a short time and alert someone. For login and expensive endpoints, fall back to a small limiter in each server's own memory. It is rough, because each server counts alone, but it is better than no limit.

**3. No `Retry-After`.** A **429** response means "too many requests". Say 1,000 clients get a 429 in the same second, and nothing tells them when to return. Many retry after a second or less, so the next second brings 1,000 requests again, and the flood continues.

The `Retry-After` header tells the client how long to wait, in seconds. But if every client waits exactly 30 seconds, they all return at the same moment. So make your own clients add **jitter**, a random extra delay. If they wait 30 to 40 seconds, the 1,000 retries spread over 10 seconds, about 100 per second. See [the cascading failures post](/posts/cascading-failures-circuit-breaker/).

## Which should you use?

| Situation | Reach for |
|---|---|
| A public API with per-customer limits | **Token bucket,** keyed by API key |
| Several servers | **A shared counter** (Redis, atomically), or limit at the gateway |
| Login and password reset | **A strict, separate limit** per account and per address |
| Expensive endpoints | **A cost per call,** so heavy calls use more tokens |
| Clients that retry | **`429` with `Retry-After`,** and clients that obey it |

If you are not sure, start at the gateway with one generous limit per API key. A rough limit that exists beats a perfect one that does not.

## The takeaway

1. Without a limit, **one misbehaving caller can slow everyone**, because every request is treated alike.
2. A rate limiter returns **429 with `Retry-After`** once a caller exceeds its share.
3. **Fixed windows** allow double bursts at the edges. A **token bucket** allows controlled bursts and a steady rate.
4. In-memory limits are **per server**, so with five servers the real limit is five times higher. Share the counter, atomically, or limit at the edge.
5. Diagnose with **top callers in the access log**. Key the limit on **account**, not just IP, and check before doing the work.
