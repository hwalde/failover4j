package de.entwicklertraining.failover4j.examples;

import de.entwicklertraining.failover4j.Failover;
import de.entwicklertraining.failover4j.HttpFailureException;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class JdbcBlockStoreTest {

    @Test
    void whatOneInstanceLearnsTheOtherKnows() throws Exception {
        JdbcDataSource database = new JdbcDataSource();
        database.setURL("jdbc:h2:mem:blocks;DB_CLOSE_DELAY=-1");
        try (var connection = database.getConnection(); var statement = connection.createStatement()) {
            statement.execute("CREATE TABLE llm_block (route VARCHAR(200) PRIMARY KEY, kind VARCHAR(40) NOT NULL, "
                    + "reason VARCHAR(400), since TIMESTAMP(3) NOT NULL, blocked_until TIMESTAMP(3) NOT NULL, "
                    + "level INT NOT NULL, strict BOOLEAN NOT NULL)");
        }
        Failover<String> one = instance(database);
        Failover<String> two = instance(database);

        one.call(route -> {
            if (route.equals("a")) throw new HttpFailureException(402, "Insufficient credits", null);
            return route;
        });

        assertThat(two.<String>call(route -> route)).isEqualTo("b");
        assertThat(two.status().get(0).block().reason()).contains("Insufficient credits");
        two.reset("a");
        assertThat(one.<String>call(route -> route)).isEqualTo("a");
    }

    private static Failover<String> instance(JdbcDataSource database) {
        return Failover.<String>builder().route("a").route("b").blockStore(new JdbcBlockStore(database)).build();
    }
}
