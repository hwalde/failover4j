package de.entwicklertraining.failover4j;

/**
 * Where blocks are kept. By default in memory, which is right for a single instance of your application.
 * If it runs several times, put them into a shared place such as Redis or your database, so that every instance
 * profits from what one of them has learned.
 *
 * <p>Keep a block for some time after {@link Block#until()}, a day is plenty: it is needed to tell a relapse from a
 * first failure. Losing one does no harm. If a method throws, the library logs it and carries on as if the route were
 * not blocked. A broken store must not take your LLM calls down.
 */
public interface BlockStore {

    /** Returns the block for this key, or null. Called before every attempt, so it should be fast. */
    Block get(String key);

    void put(String key, Block block);

    void remove(String key);
}
