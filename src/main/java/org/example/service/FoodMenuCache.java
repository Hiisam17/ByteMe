package org.example.service;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import org.example.dto.FoodDto;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

final class FoodMenuCache {
    private static final int MAX_ENTRIES = 128;
    private static final int MAX_ITEMS_PER_ENTRY = 1_000;
    private static final long TTL_NANOS = Duration.ofMinutes(1).toNanos();

    private final LinkedHashMap<Query, Entry> entries = new LinkedHashMap<>(16, 0.75f, true);
    private volatile long generation;

    Lookup lookup(Long categoryId, String keyword) {
        return new Lookup(new Query(categoryId, keyword), generation);
    }

    boolean isCurrent(Lookup lookup) {
        return lookup.generation() == generation;
    }

    synchronized List<Item> get(Lookup lookup) {
        if (!isCurrent(lookup)) return null;

        Entry entry = entries.get(lookup.query());
        if (entry == null) return null;
        if (System.nanoTime() - entry.loadedAt() >= TTL_NANOS) {
            entries.remove(lookup.query());
            return null;
        }
        return entry.items();
    }

    void put(Lookup lookup, List<FoodDto> foods) {
        if (foods.size() > MAX_ITEMS_PER_ENTRY) return;
        List<Item> items = foods.stream().map(Item::fromFood).toList();
        synchronized (this) {
            // A read that started before invalidation cannot repopulate the cache.
            if (!isCurrent(lookup)) return;
            entries.put(lookup.query(), new Entry(items, System.nanoTime()));
            if (entries.size() > MAX_ENTRIES) entries.pollFirstEntry();
        }
    }

    void invalidateAfterCommit() {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            invalidate();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                invalidate();
            }
        });
    }

    private synchronized void invalidate() {
        generation++;
        entries.clear();
    }

    record Query(Long categoryId, String keyword) {}

    record Lookup(Query query, long generation) {}

    private record Entry(List<Item> items, long loadedAt) {}

    record Item(Long id, Long categoryId, String name, String description, BigDecimal price,
                String imageUrl, String status) {
        private static Item fromFood(FoodDto food) {
            return new Item(food.id(), food.categoryId(), food.name(), food.description(), food.price(),
                    food.imageUrl(), food.status());
        }

        FoodDto withStock(Integer stockQuantity) {
            return new FoodDto(id, categoryId, name, description, price, imageUrl, stockQuantity, status);
        }
    }
}
