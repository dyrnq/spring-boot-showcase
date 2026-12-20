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
 * 配置属性支持矩阵：README 里那张表和代码里的断言共用同一份数据。
 *
 * <p>回答的是一个很具体的问题：{@code server.*} 里的配置，配上去到底有没有用。
 * 元数据里存在一个属性，不代表它在目标容器上真的会被读到 ——
 * 有的属性只对某一个容器有意义，有的在 Boot 3.4 里已经被删掉（配了也不生效），
 * 还有的配错了值会让容器直接起不来。</p>
 *
 * <p>数据放在 {@code e2e/src/test/resources/property-matrix.yaml}，
 * 期望值一律是实测出来的。</p>
 */
final class PropertyMatrix {

    /** 容器在表里的固定顺序。 */
    static final List<String> CONTAINERS = BehaviorMatrix.CONTAINERS;

    /** README 里包住自动生成表格的标记。 */
    static final String BEGIN_MARK = "<!-- properties:begin -->";

    static final String END_MARK = "<!-- properties:end -->";

    /**
     * 一条配置属性的结局。
     */
    enum Outcome {

        /** 配了有效果。 */
        EFFECTIVE("生效"),

        /** 容器正常起来了，但这条配置没有改变任何可观测的行为。 */
        INEFFECTIVE("无效"),

        /** 容器直接启动失败。 */
        STARTUP_FAILURE("起不来");

        private final String label;

        Outcome(String label) {
            this.label = label;
        }

        String label() {
            return label;
        }

        static Outcome parse(String value) {
            for (Outcome outcome : values()) {
                if (outcome.label.equals(value)) {
                    return outcome;
                }
            }
            throw new IllegalStateException("未知的配置属性结论: " + value + "（只能是 生效 / 无效 / 起不来）");
        }
    }

    /**
     * 一组配置属性。
     *
     * <p>一组里的属性共用一次容器启动，所以同组的属性之间不能互相干扰 ——
     * 否则就分不清到底是哪一条配置起了作用。</p>
     */
    record Group(String id, Kind kind, List<String> args) {

        enum Kind {
            /** 正常启动，然后观察行为有没有变。 */
            NORMAL,
            /** 期待容器启动失败。 */
            STARTUP_FAILURE
        }
    }

    /**
     * 一条配置属性。
     *
     * @param id       属性标识，代码里用它取期望值
     * @param title    配置属性的全名
     * @param scope    作用范围：{@code 通用} 或 {@code 仅 tomcat} 之类
     * @param group    属于哪一组
     * @param expected 各容器实测出来的结论
     * @param note     补充说明，会显示在表格最后一列
     * @param match    启动失败的日志里该出现哪段文字，默认跟标题一样
     */
    record Property(String id, String title, String scope, String group,
                    Map<String, Outcome> expected, String note, String match) {

        Outcome expectedFor(String module) {
            Outcome outcome = expected.get(module);
            if (outcome == null) {
                throw new IllegalStateException("配置属性 " + id + " 没有 " + module + " 的期望值");
            }
            return outcome;
        }
    }

    private final List<Group> groups;
    private final List<Property> properties;

    private PropertyMatrix(List<Group> groups, List<Property> properties) {
        this.groups = groups;
        this.properties = properties;
    }

    /**
     * 从测试资源里加载配置属性矩阵。
     */
    static PropertyMatrix load() {
        try (InputStream in = PropertyMatrix.class.getResourceAsStream("/property-matrix.yaml")) {
            if (in == null) {
                throw new IllegalStateException("找不到测试资源 property-matrix.yaml");
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> root = new Yaml().load(in);

            List<Group> groups = new ArrayList<>();
            for (Object item : asList(root.get("groups"), "groups")) {
                @SuppressWarnings("unchecked")
                Map<String, Object> map = (Map<String, Object>) item;
                List<String> args = new ArrayList<>();
                for (Object arg : asList(map.get("args"), "args")) {
                    args.add(String.valueOf(arg));
                }
                groups.add(new Group(
                        String.valueOf(map.get("id")),
                        Group.Kind.valueOf(String.valueOf(map.getOrDefault("kind", "NORMAL"))),
                        args));
            }

            List<Property> properties = new ArrayList<>();
            for (Object item : asList(root.get("properties"), "properties")) {
                @SuppressWarnings("unchecked")
                Map<String, Object> map = (Map<String, Object>) item;
                @SuppressWarnings("unchecked")
                Map<String, Object> expected = (Map<String, Object>) map.get("expected");
                Map<String, Outcome> parsed = new LinkedHashMap<>();
                expected.forEach((container, value) -> parsed.put(container, Outcome.parse(String.valueOf(value))));
                properties.add(new Property(
                        String.valueOf(map.get("id")),
                        String.valueOf(map.get("title")),
                        String.valueOf(map.get("scope")),
                        String.valueOf(map.get("group")),
                        parsed,
                        map.get("note") == null ? "" : String.valueOf(map.get("note")),
                        map.get("match") == null ? String.valueOf(map.get("title"))
                                : String.valueOf(map.get("match"))));
            }

            return new PropertyMatrix(groups, properties);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static List<?> asList(Object value, String field) {
        if (!(value instanceof List<?> list)) {
            throw new IllegalStateException("property-matrix.yaml 里没有 " + field + " 列表");
        }
        return list;
    }

    List<Group> groups() {
        return groups;
    }

    List<Property> properties() {
        return properties;
    }

    /**
     * 某一组里的全部属性。
     */
    List<Property> propertiesIn(String groupId) {
        List<Property> result = new ArrayList<>();
        for (Property property : properties) {
            if (property.group().equals(groupId)) {
                result.add(property);
            }
        }
        return result;
    }

    /**
     * 渲染成 README 里那张 markdown 表格（不含外层的标记行）。
     */
    String renderTable() {
        StringBuilder sb = new StringBuilder();
        sb.append("| 配置属性 | 作用范围 | tomcat | jetty | undertow | 验证方式 |\n");
        sb.append("|---|---|---|---|---|---|\n");
        for (Property property : properties) {
            sb.append("| `").append(escape(property.title())).append("` | ");
            sb.append(escape(property.scope())).append(" | ");
            for (int i = 0; i < CONTAINERS.size(); i++) {
                if (i > 0) {
                    sb.append(" | ");
                }
                sb.append(property.expectedFor(CONTAINERS.get(i)).label());
            }
            sb.append(" | ").append(escape(property.note())).append(" |\n");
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
