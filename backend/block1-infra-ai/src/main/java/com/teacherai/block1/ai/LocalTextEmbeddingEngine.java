package com.teacherai.block1.ai;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 确定性本地双语语义特征向量引擎（无外部付费依赖、无随机向量、文档与查询严格同空间同维度）。
 *
 * <p>基于中英文混合子词与 N-gram 特征（汉字 unigram/bigram/trigram、英文词干与字符 3/4-gram、
 * 常见算法/数学符号），结合次线性词频权重 {@code 1 + ln(tf)} 与 SHA-256 符号哈希投影，
 * 最终 L2 归一化为稠密浮点向量，用于本地余弦相似度检索。</p>
 */
public final class LocalTextEmbeddingEngine {

    private static final Pattern LATIN_OR_NUM = Pattern.compile("[a-z0-9_]+");
    private static final Pattern TECH_OPERATOR = Pattern.compile("(<=|>=|==|!=|->|//|\\*\\*|-1|\\bo\\([^)]{1,16}\\))");

    private final int dimension;

    public LocalTextEmbeddingEngine(int dimension) {
        this.dimension = Math.clamp(dimension, 64, 1024);
    }

    public int dimension() {
        return dimension;
    }

    public String modelId() {
        return "local-bilingual-ngram-" + dimension;
    }

    public List<float[]> embed(List<String> texts) {
        if (texts == null || texts.isEmpty()) {
            return List.of();
        }
        List<float[]> vectors = new ArrayList<>(texts.size());
        for (String text : texts) {
            vectors.add(embedOne(text));
        }
        return vectors;
    }

    public float[] embedOne(String text) {
        double[] acc = new double[dimension];
        if (text == null || text.isBlank()) {
            return new float[dimension];
        }
        String normalized = text.toLowerCase(Locale.ROOT).trim();
        Map<String, FeatureCount> features = new HashMap<>();

        extractHanFeatures(normalized, features);
        extractLatinFeatures(normalized, features);
        extractOperatorFeatures(normalized, features);

        if (features.isEmpty()) {
            addFeature(features, "raw:" + normalized, 1.0);
        }

        for (Map.Entry<String, FeatureCount> entry : features.entrySet()) {
            FeatureCount fc = entry.getValue();
            double tfWeight = fc.baseWeight * (1.0 + Math.log(fc.count));
            projectSigned(entry.getKey(), tfWeight, acc);
        }

        double normSq = 0.0;
        for (double v : acc) {
            normSq += v * v;
        }
        float[] result = new float[dimension];
        if (normSq <= 0.0) {
            return result;
        }
        double invNorm = 1.0 / Math.sqrt(normSq);
        for (int i = 0; i < dimension; i++) {
            result[i] = (float) (acc[i] * invNorm);
        }
        return result;
    }

    private void extractHanFeatures(String text, Map<String, FeatureCount> features) {
        StringBuilder run = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (isHan(ch)) {
                run.append(ch);
            } else if (!run.isEmpty()) {
                addHanRun(run.toString(), features);
                run.setLength(0);
            }
        }
        if (!run.isEmpty()) {
            addHanRun(run.toString(), features);
        }
    }

    private void addHanRun(String run, Map<String, FeatureCount> features) {
        int len = run.length();
        for (int i = 0; i < len; i++) {
            addFeature(features, "h1:" + run.charAt(i), 0.55);
            if (i + 2 <= len) {
                addFeature(features, "h2:" + run.substring(i, i + 2), 1.45);
            }
            if (i + 3 <= len) {
                addFeature(features, "h3:" + run.substring(i, i + 3), 1.65);
            }
        }
    }

    private void extractLatinFeatures(String text, Map<String, FeatureCount> features) {
        Matcher matcher = LATIN_OR_NUM.matcher(text);
        while (matcher.find()) {
            String token = matcher.group();
            if (token.length() < 2) {
                continue;
            }
            addFeature(features, "w:" + token, 1.8);
            // Split snake_case sub-tokens (e.g. binary_search -> binary, search)
            if (token.indexOf('_') >= 0) {
                for (String part : token.split("_+")) {
                    if (part.length() >= 2) {
                        addFeature(features, "ws:" + part, 1.25);
                    }
                }
            }
            // Character 3-grams for partial morphological match
            if (token.length() >= 4) {
                for (int i = 0; i + 3 <= token.length(); i++) {
                    addFeature(features, "c3:" + token.substring(i, i + 3), 0.55);
                }
            }
        }
    }

    private void extractOperatorFeatures(String text, Map<String, FeatureCount> features) {
        Matcher matcher = TECH_OPERATOR.matcher(text);
        while (matcher.find()) {
            addFeature(features, "op:" + matcher.group(1), 1.1);
        }
    }

    private void addFeature(Map<String, FeatureCount> map, String key, double baseWeight) {
        FeatureCount fc = map.get(key);
        if (fc == null) {
            map.put(key, new FeatureCount(baseWeight));
        } else {
            fc.count++;
        }
    }

    private void projectSigned(String feature, double weight, double[] acc) {
        byte[] digest = sha256(feature);
        // Two independent signed projections reduce hash collision variance
        int h1 = ((digest[0] & 0xFF) << 24) | ((digest[1] & 0xFF) << 16)
                | ((digest[2] & 0xFF) << 8) | (digest[3] & 0xFF);
        int idx1 = Math.floorMod(h1, dimension);
        double sign1 = (digest[4] & 1) == 0 ? 1.0 : -1.0;
        acc[idx1] += sign1 * weight;

        int h2 = ((digest[5] & 0xFF) << 24) | ((digest[6] & 0xFF) << 16)
                | ((digest[7] & 0xFF) << 8) | (digest[8] & 0xFF);
        int idx2 = Math.floorMod(h2, dimension);
        double sign2 = (digest[9] & 1) == 0 ? 1.0 : -1.0;
        acc[idx2] += sign2 * (weight * 0.5);
    }

    private static byte[] sha256(String value) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return md.digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private static boolean isHan(char ch) {
        return Character.UnicodeScript.of(ch) == Character.UnicodeScript.HAN;
    }

    private static final class FeatureCount {
        final double baseWeight;
        int count = 1;

        FeatureCount(double baseWeight) {
            this.baseWeight = baseWeight;
        }
    }
}
