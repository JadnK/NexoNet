package de.jadenk.nexonet.node.util;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/** Fixed-size, thread-safe buffer that keeps the newest {@code capacity} elements. */
public final class RingBuffer<T> {

    private final int capacity;
    private final ArrayDeque<T> items;

    public RingBuffer(int capacity) {
        this.capacity = Math.max(1, capacity);
        this.items = new ArrayDeque<>(Math.min(this.capacity, 256));
    }

    public synchronized void add(T item) {
        if (items.size() == capacity) {
            items.removeFirst();
        }
        items.addLast(item);
    }

    public synchronized void addAll(Collection<T> values) {
        for (T value : values) {
            add(value);
        }
    }

    public synchronized List<T> tail(int count) {
        int size = items.size();
        int skip = Math.max(0, size - count);
        List<T> result = new ArrayList<>(Math.min(count, size));
        int index = 0;
        for (T item : items) {
            if (index++ >= skip) {
                result.add(item);
            }
        }
        return result;
    }

    public synchronized void clear() {
        items.clear();
    }

    public synchronized int size() {
        return items.size();
    }
}
