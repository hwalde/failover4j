package de.entwicklertraining.failover4j.examples;

import de.entwicklertraining.failover4j.Block;
import de.entwicklertraining.failover4j.BlockStore;
import de.entwicklertraining.failover4j.FailureKind;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;

/**
 * THE SITUATION
 * Your application runs on five servers. The key of a provider expires, and all five have to find out for themselves,
 * and all five send you a mail. With this class they share what they know, through the database that you have anyway.
 *
 * HOW TO USE IT
 * Create the table, copy this class and hand it over: {@code Failover.builder().blockStore(new JdbcBlockStore(database))}.
 * There is nothing to start here, JdbcBlockStoreTest shows two instances that share a table. For two or three servers
 * you hardly need it.
 *
 * <pre>{@code
 * CREATE TABLE llm_block (
 *     route VARCHAR(200) PRIMARY KEY, kind VARCHAR(40) NOT NULL, reason VARCHAR(400),
 *     since TIMESTAMP(3) NOT NULL, blocked_until TIMESTAMP(3) NOT NULL, level INT NOT NULL, strict BOOLEAN NOT NULL)
 * }</pre>
 */
public class JdbcBlockStore implements BlockStore {

    private final DataSource database;

    public JdbcBlockStore(DataSource database) {
        this.database = database;
    }

    @Override
    public Block get(String key) {
        return run("SELECT * FROM llm_block WHERE route = ?", statement -> {
            statement.setString(1, key);
            try (ResultSet row = statement.executeQuery()) {
                return !row.next() ? null : new Block(FailureKind.valueOf(row.getString("kind")), row.getString("reason"),
                        row.getTimestamp("since").toInstant(), row.getTimestamp("blocked_until").toInstant(),
                        row.getInt("level"), row.getBoolean("strict"));
            }
        });
    }

    @Override
    public void put(String key, Block block) {
        remove(key);   // if two instances do this at once, one of them fails. No harm done, the route is blocked.
        run("INSERT INTO llm_block (route, kind, reason, since, blocked_until, level, strict) VALUES (?,?,?,?,?,?,?)",
                statement -> {
                    statement.setString(1, key);
                    statement.setString(2, block.kind().name());
                    statement.setString(3, block.reason());
                    statement.setTimestamp(4, Timestamp.from(block.since()));
                    statement.setTimestamp(5, Timestamp.from(block.until()));
                    statement.setInt(6, block.level());
                    statement.setBoolean(7, block.strict());
                    return statement.executeUpdate();
                });
    }

    @Override
    public void remove(String key) {
        run("DELETE FROM llm_block WHERE route = ?", statement -> {
            statement.setString(1, key);
            return statement.executeUpdate();
        });
    }

    private interface Work<T> {
        T apply(PreparedStatement statement) throws SQLException;
    }

    private <T> T run(String sql, Work<T> work) {
        try (Connection connection = database.getConnection(); PreparedStatement statement = connection.prepareStatement(sql)) {
            return work.apply(statement);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }
}
