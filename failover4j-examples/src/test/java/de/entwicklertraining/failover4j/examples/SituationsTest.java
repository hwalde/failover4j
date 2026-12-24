package de.entwicklertraining.failover4j.examples;

import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.Isolated;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/** Every example in situations/ prints what its comment promises. Only alerts may come a little earlier or later. */
@Isolated("redirects System.out")
@Execution(ExecutionMode.SAME_THREAD)
class SituationsTest {

    private static final Path SOURCES = Path.of("src/main/java/de/entwicklertraining/failover4j/examples/situations");

    static List<String> situations() throws IOException {
        try (Stream<Path> files = Files.list(SOURCES)) {
            return files.map(file -> file.getFileName().toString().replace(".java", "")).sorted().toList();
        }
    }

    @ParameterizedTest
    @MethodSource("situations")
    void printsWhatItPromises(String name) throws Exception {
        List<String> promised = Files.readAllLines(SOURCES.resolve(name + ".java")).stream()
                .dropWhile(line -> !line.equals(" * WHAT YOU WILL SEE")).skip(1)
                .takeWhile(line -> !line.equals(" *"))
                .map(line -> line.substring(3).strip()).toList();
        assertThat(promised).isNotEmpty();

        boolean alerts = promised.stream().anyMatch(line -> line.startsWith("MAIL TO YOU"));    // from another thread
        if (alerts) assertThat(run(name)).containsExactlyInAnyOrderElementsOf(promised);
        else assertThat(run(name)).containsExactlyElementsOf(promised);
    }

    private static List<String> run(String name) throws Exception {
        PrintStream console = System.out;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
        try {
            Class.forName(SituationsTest.class.getPackageName() + ".situations." + name)
                    .getMethod("main", String[].class).invoke(null, (Object) new String[0]);
        } finally {
            System.setOut(console);
        }
        return captured.toString(StandardCharsets.UTF_8).lines().map(String::strip).toList();
    }
}
