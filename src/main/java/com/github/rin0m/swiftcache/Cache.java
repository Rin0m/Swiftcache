package com.github.rin0m.swiftcache;

import java.time.Duration;
import java.util.Optional;
import java.util.function.Function;

public interface Cache<K, V> {

  void put(K key, V value);

  void put(K key, V value, Duration ttl);

  Optional<V> get(K key);

  V getOrCompute(K key, Function<? super K, ? extends V> loader);

  boolean remove(K key);

  void clear();

  int size();

  int evictExpired();

  CacheStats stats();
}