package com.github.rin0m.swiftcache;

public record CacheStats(
    long hits,
    long misses,
    long evictions,
    long expirations
) {
  public long totalRequests(){
    return hits + misses;
  }
  public double hitRate(){
    long total = totalRequests();
    return total == 0 ? 0.0 : (double) hits/total;
  }
}
