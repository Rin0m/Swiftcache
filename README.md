# SwiftCache

[![CI](https://github.com/Rin0m/Swiftcache/actions/workflows/ci.yml/badge.svg)](https://github.com/Rin0m/Swiftcache/actions/workflows/ci.yml)

A lightweight, **zero-dependency**, thread-safe **in-memory LRU + TTL cache library** for **Java 21**.

## Features

- **O(1) LRU Eviction** backed by an access-ordered `LinkedHashMap`
- **TTL (Time-To-Live) Expiration** with default and per-entry durations
- **Smart Capacity Management** — clears expired entries before evicting live LRU items
- **Cache-Aside Helper** via `getOrCompute(key, loader)`
- **Thread-Safe** under concurrent access (`ReentrantLock`)
- **Live Metrics** (`CacheStats` record: hits, misses, evictions, expirations, hit rate)
- **Deterministic Testing** via injectable `java.time.Clock` (zero `Thread.sleep()` in tests)
- **Zero Runtime Dependencies** — pure Java 21 standard library

## Quick Start

### Basic Usage

```java
import com.github.rin0m.swiftcache.Cache;
import com.github.rin0m.swiftcache.CacheStats;
import com.github.rin0m.swiftcache.SwiftCache;

import java.time.Duration;

Cache<String, String> cache = SwiftCache.<String, String>builder()
        .maxSize(1_000)
        .defaultTtl(Duration.ofMinutes(5))
        .build();

// Store and retrieve values
cache.put("user:42", "Alice");
cache.get("user:42"); // Optional.of("Alice")

// Store with custom per-entry TTL
cache.put("otp:42", "918273", Duration.ofSeconds(30));

// Cache-aside pattern (loads only on cache miss)
String profile = cache.getOrCompute("profile:42", key -> loadFromDatabase(key));

// Inspect cache performance
CacheStats stats = cache.stats();
System.out.printf("Hit rate: %.1f%%%n", stats.hitRate() * 100);
```

### Build & Run Tests

```bash
mvn test
```

## Design Highlights

| Aspect | Implementation | Why |
|---|---|---|
| **Eviction Policy** | Access-ordered `LinkedHashMap` | Guaranteed $O(1)$ lookup, update, and LRU eviction |
| **Expiration** | Lazy check on read + active `evictExpired()` | No background thread overhead; never serves stale entries |
| **Concurrency** | `ReentrantLock` with `try/finally` | Keeps map access-order and metrics atomically consistent |
| **Testability** | Injectable `java.time.Clock` | Fast, deterministic TTL tests without flaky `Thread.sleep()` |

## Project Structure

```text
src/
├── main/java/com/github/rin0m/swiftcache
│   ├── Cache.java        # Generic Cache<K, V> interface
│   ├── CacheStats.java   # Immutable metrics snapshot record
│   └── SwiftCache.java   # Thread-safe LRU + TTL implementation & fluent Builder
└── test/java/com/github/rin0m/swiftcache
    └── SwiftCacheTest.java # Unit, TTL (MutableClock), and multithreaded stress tests
```