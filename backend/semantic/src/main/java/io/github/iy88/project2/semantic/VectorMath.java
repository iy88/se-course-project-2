package io.github.iy88.project2.semantic;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;

final class VectorMath {
    private VectorMath() { }

    static String digest(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static double[] normalized(double[] values) {
        double norm = Math.sqrt(Arrays.stream(values).map(v -> v * v).sum());
        if (!Double.isFinite(norm) || norm == 0) {
            return null;
        }
        return Arrays.stream(values).map(v -> v / norm).toArray();
    }

    static double[] mean(List<double[]> inputs) {
        if (inputs.isEmpty()) {
            return null;
        }
        double[] sum = new double[inputs.getFirst().length];
        for (var input : inputs) {
            for (int i = 0; i < sum.length; i++) {
                sum[i] += input[i];
            }
        }
        return normalized(sum);
    }

    static double[] replay(List<double[]> observations, double alpha) {
        double[] ema = observations.getFirst().clone();
        for (var next : observations.subList(1, observations.size())) {
            for (int i = 0; i < ema.length; i++) {
                ema[i] = (1 - alpha) * ema[i] + alpha * next[i];
            }
        }
        return ema;
    }

    static double cosine(double[] unit, double[] other) {
        double score = 0;
        for (int i = 0; i < unit.length; i++) {
            score += unit[i] * other[i];
        }
        return score;
    }
}
