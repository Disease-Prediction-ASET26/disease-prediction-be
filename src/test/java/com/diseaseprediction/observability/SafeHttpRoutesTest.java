package com.diseaseprediction.observability;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

class SafeHttpRoutesTest {
    private static final Pattern PATH_KEY = Pattern.compile("(?m)^  (/[^\\s]+):\\s*$");

    @Test
    void telemetryRouteAllowlistTracksEveryOpenApiPath() throws IOException {
        Path specs = Path.of("src/main/resources/openapi");
        Set<String> paths;
        try (var files = Files.list(specs)) {
            paths =
                    files.filter(path -> path.toString().endsWith(".yaml"))
                            .flatMap(
                                    path -> {
                                        try {
                                            String yaml = Files.readString(path);
                                            var matcher = PATH_KEY.matcher(yaml);
                                            var found = new TreeSet<String>();
                                            while (matcher.find()) {
                                                found.add(matcher.group(1));
                                            }
                                            return found.stream();
                                        } catch (IOException failure) {
                                            throw new java.io.UncheckedIOException(failure);
                                        }
                                    })
                            .collect(Collectors.toCollection(TreeSet::new));
        }

        paths = new TreeSet<>(paths);
        paths.add(SafeHttpRoutes.UNMATCHED_ROUTE);
        assertEquals(paths, SafeHttpRoutes.SERVER_ROUTES);
    }
}
