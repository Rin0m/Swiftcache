package com.github.rin0m.swiftcache;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SwiftCacheTest {

  @Test
  void putAndGetReturnsStoredValue() {
    Cache<String, String> cache = SwiftCache.<String, String>builder()
        .maxSize(10)
        .build();

    cache.put("user:1", "Alice");

    assertEquals(Optional.of("Alice"), cache.get("user:1"));
    assertEquals(Optional.empty(), cache.get("user:999"));
    assertEquals(1, cache.size());
  }

  @Test
  void evictsLeastRecentlyUsedEntryWhenCapacityExceeded() {
    Cache<String, Integer> cache = SwiftCache.<String, Integer>builder()
        .maxSize(2)
        .build();

    cache.put("a", 1);
    cache.put("b", 2);
    // Access "a" so "b" becomes least recently used
    assertEquals(Optional.of(1), cache.get("a"));

    cache.put("c", 3);

    assertEquals(Optional.of(1), cache.get("a"));
    assertEquals(Optional.empty(), cache.get("b"));
    assertEquals(Optional.of(3), cache.get("c"));
    assertEquals(1, cache.stats().evictions());
  }

  @Test
  void expiresEntriesAfterDefaultTtl() {
    MutableClock clock = new MutableClock(Instant.parse("2026-01-01T10:00:00Z"));
    Cache<String, String> cache = SwiftCache.<String, String>builder()
        .maxSize(10)
        .defaultTtl(Duration.ofSeconds(10))
        .clock(clock)
        .build();

    cache.put("token", "abc123");
    clock.advance(Duration.ofSeconds(9));
    assertEquals(Optional.of("abc123"), cache.get("token"));

    clock.advance(Duration.ofSeconds(1));
    assertEquals(Optional.empty(), cache.get("token"));
    assertEquals(0, cache.size());
  }

  @Test
  void supportsCustomPerEntryTtl() {
    MutableClock clock = new MutableClock(Instant.parse("2026-01-01T10:00:00Z"));
    Cache<String, String> cache = SwiftCache.<String, String>builder()
        .maxSize(10)
        .defaultTtl(Duration.ofMinutes(5))
        .clock(clock)
        .build();

    cache.put("short", "v1", Duration.ofSeconds(5));
    cache.put("long", "v2", Duration.ofSeconds(60));

    clock.advance(Duration.ofSeconds(10));

    assertEquals(Optional.empty(), cache.get("short"));
    assertEquals(Optional.of("v2"), cache.get("long"));
  }

  @Test
  void evictsExpiredEntriesBeforeLiveLruEntries() {
    MutableClock clock = new MutableClock(Instant.parse("2026-01-01T10:00:00Z"));
    Cache<String, Integer> cache = SwiftCache.<String, Integer>builder()
        .maxSize(2)
        .defaultTtl(Duration.ofSeconds(10))
        .clock(clock)
        .build();

    cache.put("a", 1);
    clock.advance(Duration.ofSeconds(6));
    cache.put("b", 2);
    clock.advance(Duration.ofSeconds(5)); // "a" is expired, "b" is still valid

    cache.put("c", 3);

    assertEquals(Optional.empty(), cache.get("a"));
    assertEquals(Optional.of(2), cache.get("b"));
    assertEquals(Optional.of(3), cache.get("c"));
    assertEquals(1, cache.stats().expirations());
    assertEquals(0, cache.stats().evictions());
  }

  @Test
  void getOrComputeCachesLoadedValueAndAvoidsRecomputation() {
    Cache<String, String> cache = SwiftCache.<String, String>builder()
        .maxSize(10)
        .build();
    AtomicInteger loaderCalls = new AtomicInteger();

    String first = cache.getOrCompute("k1", k -> {
      loaderCalls.incrementAndGet();
      return "computed-" + k;
    });
    String second = cache.getOrCompute("k1", k -> {
      loaderCalls.incrementAndGet();
      return "should-not-run";
    });

    assertEquals("computed-k1", first);
    assertEquals("computed-k1", second);
    assertEquals(1, loaderCalls.get());
    assertEquals(1, cache.stats().misses());
    assertEquals(1, cache.stats().hits());
  }

  @Test
  void tracksStatsAndHitRateAccurately() {
    MutableClock clock = new MutableClock(Instant.parse("2026-01-01T10:00:00Z"));
    Cache<String, Integer> cache = SwiftCache.<String, Integer>builder()
        .maxSize(2)
        .defaultTtl(Duration.ofSeconds(10))
        .clock(clock)
        .build();

    cache.put("a", 1);
    cache.put("b", 2);
    assertTrue(cache.get("a").isPresent());       // hit 1
    assertFalse(cache.get("missing").isPresent()); // miss 1
    cache.put("c", 3);                             // evicts "b" (eviction 1)
    clock.advance(Duration.ofSeconds(15));
    assertFalse(cache.get("a").isPresent());       // expiration 1 + miss 2

    CacheStats stats = cache.stats();
    assertEquals(1, stats.hits());
    assertEquals(2, stats.misses());
    assertEquals(1, stats.evictions());
    assertEquals(1, stats.expirations());
    assertEquals(3, stats.totalRequests());
    assertEquals(1.0 / 3.0, stats.hitRate(), 0.0001);
  }

  @Test
  void rejectsInvalidConfigurationAndNulls() {
    assertThrows(IllegalArgumentException.class, () -> SwiftCache.builder().maxSize(0));
    assertThrows(IllegalArgumentException.class, () -> SwiftCache.builder().defaultTtl(Duration.ZERO));
    assertThrows(IllegalArgumentException.class, () -> SwiftCache.builder().defaultTtl(Duration.ofSeconds(-5)));

    Cache<String, String> cache = SwiftCache.<String, String>builder().maxSize(5).build();
    assertThrows(NullPointerException.class, () -> cache.put(null, "v"));
    assertThrows(NullPointerException.class, () -> cache.put("k", null));
    assertThrows(NullPointerException.class, () -> cache.get(null));
  }

  @Test
  void concurrentAccessRemainsThreadSafe() throws Exception {
    int maxSize = 50;
    int threads = 8;
    int opsPerThread = 500;
    Cache<Integer, String> cache = SwiftCache.<Integer, String>builder()
        .maxSize(maxSize)
        .defaultTtl(Duration.ofMinutes(1))
        .build();

    ExecutorService pool = Executors.newFixedThreadPool(threads);
    CountDownLatch startGate = new CountDownLatch(1);
    List<Future<?>> futures = new ArrayList<>();

    for (int t = 0; t < threads; t++) {
      final int threadId = t;
      futures.add(pool.submit(() -> {
        try {
          startGate.await();
          for (int i = 0; i < opsPerThread; i++) {
            int key = (threadId * 31 + i) % 100;
            cache.put(key, "val-" + key);
            cache.get(key);
            if (i % 25 == 0) {
              cache.evictExpired();
            }
          }
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
        }
      }));
    }

    startGate.countDown();
    for (Future<?> future : futures) {
      future.get();
    }
    pool.shutdown();

    assertTrue(cache.size() <= maxSize);
    assertEquals((long) threads * opsPerThread, cache.stats().totalRequests());
  }

  private static final class MutableClock extends Clock {
    private Instant current;

    private MutableClock(Instant initial) {
      this.current = initial;
    }

    void advance(Duration duration) {
      this.current = this.current.plus(duration);
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return current;
    }
  }
}