package com.github.rin0m.swiftcache;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;

public class SwiftCache<K, V> implements Cache<K, V> {

  private final int maxSize;
  private final Duration defaultTtl;
  private final Clock clock;
  private final LinkedHashMap<K, CacheEntry<V>> storage;
  private final ReentrantLock lock = new ReentrantLock();

  private long hits;
  private long misses;
  private long evictions;
  private long expirations;

  private SwiftCache(int maxSize, Duration defaultTtl, Clock clock) {
    this.maxSize = maxSize;
    this.defaultTtl = defaultTtl;
    this.clock = clock;
    // accessOrder = true -> moves accessed entries to the end (LRU stays at the front)
    this.storage = new LinkedHashMap<>(16, 0.75f, true);
  }

  public static <K, V> Builder<K, V> builder() {
    return new Builder<>();
  }

  @Override
  public void put(K key, V value) {
    put(key, value, defaultTtl);
  }

  @Override
  public void put(K key, V value, Duration ttl) {
    Objects.requireNonNull(key, "Key must not be null");
    Objects.requireNonNull(value, "Value must not be null");
    validateTtl(ttl);

    lock.lock();
    try {
      Instant now = clock.instant();
      Instant expiresAt = ttl == null ? null : now.plus(ttl);
      storage.put(key, new CacheEntry<>(value, expiresAt));
      evictIfNeeded(now);
    } finally {
      lock.unlock();
    }
  }

  @Override
  public Optional<V> get(K key) {
    Objects.requireNonNull(key, "Key must not be null");

    lock.lock();
    try {
      CacheEntry<V> entry = storage.get(key);
      if (entry == null) {
        misses++;
        return Optional.empty();
      }
      if (entry.isExpired(clock.instant())) {
        storage.remove(key);
        expirations++;
        misses++;
        return Optional.empty();
      }
      hits++;
      return Optional.of(entry.value());
    } finally {
      lock.unlock();
    }
  }

  @Override
  public V getOrCompute(K key, Function<? super K, ? extends V> loader) {
    Objects.requireNonNull(key, "Key must not be null");
    Objects.requireNonNull(loader, "Loader function must not be null");

    lock.lock();
    try {
      Instant now = clock.instant();
      CacheEntry<V> entry = storage.get(key);
      if (entry != null) {
        if (!entry.isExpired(now)) {
          hits++;
          return entry.value();
        }
        storage.remove(key);
        expirations++;
      }

      misses++;
      V computed = Objects.requireNonNull(loader.apply(key), "Loader must not return null");
      Instant expiresAt = defaultTtl == null ? null : now.plus(defaultTtl);
      storage.put(key, new CacheEntry<>(computed, expiresAt));
      evictIfNeeded(now);
      return computed;
    } finally {
      lock.unlock();
    }
  }

  @Override
  public boolean remove(K key) {
    Objects.requireNonNull(key, "Key must not be null");

    lock.lock();
    try {
      return storage.remove(key) != null;
    } finally {
      lock.unlock();
    }
  }

  @Override
  public void clear() {
    lock.lock();
    try {
      storage.clear();
    } finally {
      lock.unlock();
    }
  }

  @Override
  public int size() {
    lock.lock();
    try {
      removeExpiredEntries(clock.instant());
      return storage.size();
    } finally {
      lock.unlock();
    }
  }

  @Override
  public int evictExpired() {
    lock.lock();
    try {
      return removeExpiredEntries(clock.instant());
    } finally {
      lock.unlock();
    }
  }

  @Override
  public CacheStats stats() {
    lock.lock();
    try {
      return new CacheStats(hits, misses, evictions, expirations);
    } finally {
      lock.unlock();
    }
  }

  private void evictIfNeeded(Instant now) {
    if (storage.size() <= maxSize) {
      return;
    }
    // First clear expired entries before evicting live LRU data
    removeExpiredEntries(now);

    while (storage.size() > maxSize) {
      K lruKey = storage.keySet().iterator().next();
      storage.remove(lruKey);
      evictions++;
    }
  }

  private int removeExpiredEntries(Instant now) {
    int removed = 0;
    Iterator<Map.Entry<K, CacheEntry<V>>> it = storage.entrySet().iterator();
    while (it.hasNext()) {
      if (it.next().getValue().isExpired(now)) {
        it.remove();
        expirations++;
        removed++;
      }
    }
    return removed;
  }

  private static void validateTtl(Duration ttl) {
    if (ttl != null && (ttl.isZero() || ttl.isNegative())) {
      throw new IllegalArgumentException("TTL must be positive");
    }
  }

  private record CacheEntry<V>(V value, Instant expiresAt) {
    boolean isExpired(Instant now) {
      return expiresAt != null && !now.isBefore(expiresAt);
    }
  }

  public static final class Builder<K, V> {
    private int maxSize = 1_000;
    private Duration defaultTtl;
    private Clock clock = Clock.systemUTC();

    public Builder<K, V> maxSize(int maxSize) {
      if (maxSize <= 0) {
        throw new IllegalArgumentException("maxSize must be greater than 0");
      }
      this.maxSize = maxSize;
      return this;
    }

    public Builder<K, V> defaultTtl(Duration defaultTtl) {
      validateTtl(defaultTtl);
      this.defaultTtl = defaultTtl;
      return this;
    }

    public Builder<K, V> clock(Clock clock) {
      this.clock = Objects.requireNonNull(clock, "Clock must not be null");
      return this;
    }

    public SwiftCache<K, V> build() {
      return new SwiftCache<>(maxSize, defaultTtl, clock);
    }
  }
}