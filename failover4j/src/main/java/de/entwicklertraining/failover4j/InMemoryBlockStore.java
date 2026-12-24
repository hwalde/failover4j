package de.entwicklertraining.failover4j;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

final class InMemoryBlockStore implements BlockStore {

    private final Map<String, Block> blocks = new ConcurrentHashMap<>();

    @Override
    public Block get(String key) {
        return blocks.get(key);
    }

    @Override
    public void put(String key, Block block) {
        blocks.put(key, block);
    }

    @Override
    public void remove(String key) {
        blocks.remove(key);
    }
}
