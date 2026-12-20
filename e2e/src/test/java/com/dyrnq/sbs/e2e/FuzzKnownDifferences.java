package com.dyrnq.sbs.e2e;

import org.yaml.snakeyaml.Yaml;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 差分测试的已知差异清单。
 *
 * <p>差分测试把同一份畸形请求发给三个容器，只要出现下面两种情况就算一条"发现"：</p>
 * <ul>
 *   <li>三个容器的状态码不全相等 —— 容器之间有差异；</li>
 *   <li>出现了 5xx 或者压根没响应 —— 有容器出问题了（三家一致也算）。</li>
 * </ul>
 *
 * <p>每一条发现都必须在 {@code e2e/src/test/resources/fuzz-known-differences.yaml} 里登记过，
 * 没登记的会让 CI 变红 —— 这就是"新发现自动变成回归保护"的地方。</p>
 */
final class FuzzKnownDifferences {

    /**
     * 一条已登记的差异。
     *
     * @param signature 三个容器的状态码，顺序固定 tomcat / jetty / undertow，0 表示没有响应
     * @param kind      {@code 差异} 或 {@code 异常}
     * @param note      为什么这是已知且可接受的
     */
    record Known(String signature, String kind, String note) {
    }

    private final Map<String, Known> known;

    private FuzzKnownDifferences(Map<String, Known> known) {
        this.known = known;
    }

    /**
     * 从测试资源里加载已知差异清单。
     */
    static FuzzKnownDifferences load() {
        try (InputStream in = FuzzKnownDifferences.class.getResourceAsStream("/fuzz-known-differences.yaml")) {
            if (in == null) {
                throw new IllegalStateException("找不到测试资源 fuzz-known-differences.yaml");
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> root = new Yaml().load(in);
            Object raw = root == null ? null : root.get("signatures");
            if (!(raw instanceof List<?> list)) {
                throw new IllegalStateException("fuzz-known-differences.yaml 里没有 signatures 列表");
            }
            Map<String, Known> parsed = new LinkedHashMap<>();
            for (Object item : list) {
                @SuppressWarnings("unchecked")
                Map<String, Object> map = (Map<String, Object>) item;
                Known entry = new Known(
                        String.valueOf(map.get("signature")),
                        String.valueOf(map.get("kind")),
                        map.get("note") == null ? "" : String.valueOf(map.get("note")));
                Known previous = parsed.put(entry.signature(), entry);
                if (previous != null) {
                    throw new IllegalStateException("已知差异清单里有重复的签名: " + entry.signature());
                }
            }
            return new FuzzKnownDifferences(parsed);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * 取一条已登记的差异；没登记过返回 {@code null}。
     */
    Known get(String signature) {
        return known.get(signature);
    }

    boolean contains(String signature) {
        return known.containsKey(signature);
    }

    List<Known> all() {
        return List.copyOf(known.values());
    }
}
