package com.iflytek.skillhub.search.postgres;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** Immutable, public-corpus means bound to the provider and preprocessing generation. */
record DiscoveryCalibration(String digest, double[] han, double[] other) {
    static DiscoveryCalibration load(String path, String rawGeneration, int dimensions, ObjectMapper mapper) {
        try (var input = Files.newInputStream(Path.of(path))) {
            byte[] bytes = input.readNBytes(2_000_001);
            if (bytes.length > 2_000_000) throw new IllegalArgumentException("Oversized discovery calibration");
            JsonNode data = mapper.readTree(bytes);
            if (data == null || !data.path("method").asText().equals("public-han-mean-v1")
                    || !data.path("rawGeneration").asText().equals(rawGeneration)) {
                throw new IllegalArgumentException("Incompatible discovery calibration");
            }
            String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
            return new DiscoveryCalibration(digest, mean(data.path("han"), dimensions), mean(data.path("other"), dimensions));
        } catch (IOException | NoSuchAlgorithmException e) {
            throw new IllegalArgumentException("Cannot load discovery calibration", e);
        }
    }

    private static double[] mean(JsonNode node, int dimensions) {
        if (!node.isArray() || node.size() != dimensions) throw new IllegalArgumentException("Invalid calibration dimensions");
        double[] values = new double[dimensions];
        double squaredLength = 0;
        for (int i = 0; i < dimensions; i++) {
            JsonNode component = node.get(i);
            if (!component.isNumber()) throw new IllegalArgumentException("Invalid calibration component");
            values[i] = component.doubleValue();
            squaredLength += values[i] * values[i];
        }
        if (!Double.isFinite(squaredLength) || squaredLength > 1.00001) throw new IllegalArgumentException("Invalid calibration mean");
        return values;
    }

    void center(String text, double[] values) {
        double[] mean = text.chars().anyMatch(ch -> ch >= 0x3400 && ch <= 0x9fff) ? han : other;
        for (int i = 0; i < values.length; i++) values[i] -= mean[i];
    }
}
