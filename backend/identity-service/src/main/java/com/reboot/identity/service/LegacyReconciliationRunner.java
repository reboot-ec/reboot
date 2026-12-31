package com.reboot.identity.service;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.boot.web.servlet.server.ConfigurableServletWebServerFactory;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.EnumMap;

@Component
@Profile("classification-review")
public class LegacyReconciliationRunner {
    private final LegacyReconciliation review;

    public LegacyReconciliationRunner(LegacyReconciliation review) {
        this.review = review;
    }

    @Bean
    static WebServerFactoryCustomizer<ConfigurableServletWebServerFactory> disableReviewListener() {
        return factory -> factory.setPort(-1);
    }

    @Bean
    CommandLineRunner reviewedBatch(ConfigurableApplicationContext context) {
        return args -> {
            run(args);
            context.close();
        };
    }

    public void run(String... args) {
        if (args.length < 1 || args.length > 2 || !args[0].startsWith("--manifest=")
                || (args.length == 2 && !"--apply".equals(args[1]))) {
            throw new IllegalArgumentException("Expected --manifest=FILE [--apply]");
        }
        boolean preview = args.length == 1;
        LegacyReconciliation.Decision[] rows;
        try {
            rows = new ObjectMapper().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                    .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .disable(com.fasterxml.jackson.databind.MapperFeature.ALLOW_COERCION_OF_SCALARS)
                    .readValue(Path.of(args[0].substring("--manifest=".length())).toFile(),
                            LegacyReconciliation.Decision[].class);
        } catch (IOException | java.nio.file.InvalidPathException invalid) {
            throw new IllegalArgumentException("Unreadable or invalid review manifest");
        }
        if (rows == null || rows.length == 0 || Arrays.stream(rows).anyMatch(row -> row == null || row.id() == null)
                || Arrays.stream(rows).map(LegacyReconciliation.Decision::id).distinct().count() != rows.length) {
            throw new IllegalArgumentException("Expected unique account IDs in a nonempty manifest");
        }
        var counts = new EnumMap<LegacyReconciliation.Result, Integer>(LegacyReconciliation.Result.class);
        var results = review.run(Arrays.asList(rows), preview);
        results.values().forEach(result -> counts.merge(result, 1, Integer::sum));
        System.out.printf("preview=%s total=%d results=%s%n", preview, rows.length, counts);
        if (results.values().stream().anyMatch(result -> switch (result) {
            case INVALID, STALE, ERROR -> true;
            default -> false;
        })) {
            throw new IllegalStateException("Review incomplete. Reconcile counts before retry.");
        }
    }
}
