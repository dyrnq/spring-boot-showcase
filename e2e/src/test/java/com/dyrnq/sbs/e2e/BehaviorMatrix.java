package com.dyrnq.sbs.e2e;

import org.yaml.snakeyaml.Yaml;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 容器行为矩阵：README 里那张对照表和代码里的断言，共用同一份数据。
 *
 * <p>数据放在 {@code e2e/src/test/resources/behavior-matrix.yaml}。
 * 以前是"结论写在 README、断言写在 Java"，两处手工同步，改一处忘另一处没人发现；
 * 现在 README 里那张表由本类渲染、断言也从本类取值，
 * {@link BehaviorMatrixDocTest} 会检查两者一致。</p>
 */
final class BehaviorMatrix {

    /** 容器在表里的固定顺序。 */
    static final List<String> CONTAINERS = List.of("tomcat", "jetty", "undertow");

    /** README 里包住自动生成表格的标记。 */
    static final String BEGIN_MARK = "<!-- matrix:begin -->";

    static final String END_MARK = "<!-- matrix:end -->";

    /**
     * 一个测量场景。
     *
     * @param id       场景标识，代码里用它取期望值
     * @param title    README 表格里显示的场景描述
     * @param metric   期望值的类型：{@code status} / {@code bytes} / {@code count} / {@code boolean} / {@code text}
     * @param expected 各容器实测出来的期望值
     * @param note     补充说明，会显示在表格最后一列
     */
    record Scenario(String id, String title, String metric, Map<String, Object> expected, String note) {

        Object expectedFor(String module) {
            Object value = expected.get(module);
            if (value == null) {
                throw new IllegalStateException("场景 " + id + " 没有 " + module + " 的期望值");
            }
            return value;
        }

        int expectedStatus(String module) {
            return ((Number) expectedFor(module)).intValue();
        }

        boolean expectedBoolean(String module) {
            return (Boolean) expectedFor(module);
        }

        /**
         * 期望的个数（比如"最多同时处理几个请求"）。
         */
        int expectedCount(String module) {
            Object value = expectedFor(module);
            if (value instanceof Number number) {
                return number.intValue();
            }
            return Integer.parseInt(String.valueOf(value).trim());
        }

        String expectedText(String module) {
            return String.valueOf(expectedFor(module));
        }
    }

    private final List<Scenario> scenarios;

    private BehaviorMatrix(List<Scenario> scenarios) {
        this.scenarios = scenarios;
    }

    /**
     * 从测试资源里加载行为矩阵。
     */
    static BehaviorMatrix load() {
        try (InputStream in = BehaviorMatrix.class.getResourceAsStream("/behavior-matrix.yaml")) {
            if (in == null) {
                throw new IllegalStateException("找不到测试资源 behavior-matrix.yaml");
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> root = new Yaml().load(in);
            Object raw = root == null ? null : root.get("scenarios");
            if (!(raw instanceof List<?> list)) {
                throw new IllegalStateException("behavior-matrix.yaml 里没有 scenarios 列表");
            }
            List<Scenario> parsed = new ArrayList<>();
            for (Object item : list) {
                @SuppressWarnings("unchecked")
                Map<String, Object> map = (Map<String, Object>) item;
                @SuppressWarnings("unchecked")
                Map<String, Object> expected = (Map<String, Object>) map.get("expected");
                parsed.add(new Scenario(
                        String.valueOf(map.get("id")),
                        String.valueOf(map.get("title")),
                        String.valueOf(map.get("metric")),
                        new LinkedHashMap<>(expected),
                        map.get("note") == null ? "" : String.valueOf(map.get("note"))));
            }
            return new BehaviorMatrix(parsed);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * 按 id 取场景；取不到直接失败，避免断言里写了一个不存在的 id 却在运行时才炸。
     */
    Scenario require(String id) {
        return scenarios.stream()
                .filter(s -> s.id().equals(id))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("行为矩阵里没有场景: " + id));
    }

    List<Scenario> scenarios() {
        return scenarios;
    }

    /**
     * 渲染成 README 里那张 markdown 表格（不含外层的标记行）。
     */
    String renderTable() {
        StringBuilder sb = new StringBuilder();
        sb.append("| 场景 | tomcat | jetty | undertow | 说明 |\n");
        sb.append("|---|---|---|---|---|\n");
        for (Scenario scenario : scenarios) {
            sb.append("| ").append(escape(scenario.title())).append(" | ");
            for (int i = 0; i < CONTAINERS.size(); i++) {
                if (i > 0) {
                    sb.append(" | ");
                }
                sb.append(escape(String.valueOf(scenario.expectedFor(CONTAINERS.get(i)))));
            }
            sb.append(" | ").append(escape(scenario.note())).append(" |\n");
        }
        return sb.toString();
    }

    /**
     * 表格单元格里的 {@code |} 会把表格拆散，要转义。
     */
    private static String escape(String value) {
        return value.replace("|", "\\|");
    }
}
