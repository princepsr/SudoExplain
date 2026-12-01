// Three small demos for the rate limiting post.
// Run: java RateLimitDemo.java
public class RateLimitDemo {

    // The token bucket from the post (one process).
    static class TokenBucket {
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

    // A fixed window counter. The time is passed in, so the
    // output is the same on every run.
    static class FixedWindow {
        private final int limit;
        private final long windowMs;
        private long windowStart = 0;
        private int count = 0;

        FixedWindow(int limit, long windowMs) {
            this.limit = limit;
            this.windowMs = windowMs;
        }

        boolean tryAcquire(long nowMs) {
            long start = nowMs / windowMs * windowMs;
            if (start != windowStart) {
                windowStart = start;
                count = 0;
            }
            if (count < limit) {
                count++;
                return true;
            }
            return false;
        }
    }

    public static void main(String[] args) throws Exception {
        // Demo 1: the fixed window flaw. Limit: 5 per second.
        // 5 requests at the end of one window, 5 at the start of
        // the next window.
        FixedWindow window = new FixedWindow(5, 1000);
        int allowed = 0;
        for (long t = 900; t < 1100; t += 20) {
            if (window.tryAcquire(t)) allowed++;
        }
        System.out.println("Fixed window, limit 5 per second:");
        System.out.println("  10 requests between 900 ms and 1080 ms");
        System.out.println("  allowed: " + allowed
                + " (in under 200 ms)");

        // Demo 2: a token bucket allows a burst, then a steady rate.
        // Capacity 5, refill 1 token per second.
        // One request every 100 ms for 4 seconds.
        TokenBucket bucket = new TokenBucket(5, 1);
        long start = System.currentTimeMillis();
        int burst = 0, later = 0;
        System.out.println();
        System.out.println("Token bucket, capacity 5, 1 token/second:");
        for (int i = 0; i < 40; i++) {
            long ms = System.currentTimeMillis() - start;
            boolean ok = bucket.tryAcquire();
            if (ok && ms < 1000) burst++;
            else if (ok) later++;
            if (ok && ms >= 1000) {
                System.out.println("  allowed at about "
                        + (ms / 100 * 100) + " ms");
            }
            Thread.sleep(100);
        }
        System.out.println("  allowed in the first second: " + burst);
        System.out.println("  allowed in the next 3 seconds: " + later);

        // Demo 3: one bucket per server. Limit: 5, almost no refill.
        // One caller sends 15 requests. A load balancer spreads
        // them over 3 servers.
        TokenBucket[] servers = new TokenBucket[3];
        for (int i = 0; i < 3; i++) servers[i] = new TokenBucket(5, 0.001);
        int perServer = 0;
        for (int i = 0; i < 15; i++) {
            if (servers[i % 3].tryAcquire()) perServer++;
        }
        TokenBucket shared = new TokenBucket(5, 0.001);
        int sharedAllowed = 0;
        for (int i = 0; i < 15; i++) {
            if (shared.tryAcquire()) sharedAllowed++;
        }
        System.out.println();
        System.out.println("Limit 5, one caller sends 15 requests:");
        System.out.println("  3 servers, one bucket each: allowed "
                + perServer);
        System.out.println("  one shared bucket: allowed "
                + sharedAllowed);
    }
}
