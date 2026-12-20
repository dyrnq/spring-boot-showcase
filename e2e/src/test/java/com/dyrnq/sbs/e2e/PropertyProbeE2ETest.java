package com.dyrnq.sbs.e2e;

import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.fail;

/**
 * 配置属性支持矩阵：{@code server.*} 里的配置在三个容器上到底有没有用。
 *
 * <p>和 {@link ContainerE2ETest} 那套行为矩阵是同一个思路，
 * 只是这里量的是"配置"而不是"请求"：把一条配置加到启动参数里，
 * 再发一个能暴露差异的请求，看这条配置到底有没有真的被容器读到。</p>
 *
 * <p>一条属性一个结论，三种可能：生效 / 无效 / 起不来。
 * 期望值在 {@code e2e/src/test/resources/property-matrix.yaml} 里，
 * 一律是实测出来的。</p>
 */
@ExtendWith(ContainerLogDumpExtension.class)
class PropertyProbeE2ETest {

    private static final PropertyMatrix MATRIX = PropertyMatrix.load();

    @ParameterizedTest(name = "[{0}] 配置属性支持矩阵")
    @MethodSource("com.dyrnq.sbs.e2e.Containers#stream")
    void propertySupportMatrix(String module) throws Exception {
        // 先把所有组都跑完、记下实测结论，最后再统一断言。
        // 这样一个属性的期望值写错不会挡住后面属性的测量。
        List<Measurement> measurements = new ArrayList<>();

        for (PropertyMatrix.Group group : MATRIX.groups()) {
            List<PropertyMatrix.Property> properties = MATRIX.propertiesIn(group.id());
            if (properties.isEmpty()) {
                fail("配置组 " + group.id() + " 里没有任何属性");
            }
            measureGroup(module, group, properties, measurements);
        }

        writeRecord(module, measurements);
        assertAll(measurements);
    }

    /**
     * 跑一组配置，把每个属性的实测结论记下来。
     */
    private void measureGroup(String module, PropertyMatrix.Group group,
                              List<PropertyMatrix.Property> properties, List<Measurement> measurements) {
        if (group.kind() == PropertyMatrix.Group.Kind.STARTUP_FAILURE) {
            measureStartupFailure(module, group, properties, measurements);
            return;
        }
        try (ContainerApp app = ContainerApp.launch(module, group.args().toArray(String[]::new))) {
            for (PropertyMatrix.Property property : properties) {
                PropertyProbe.Verdict verdict = PropertyProbe.get(property.id()).run(app);
                measurements.add(new Measurement(property, module,
                        verdict.applied() ? PropertyMatrix.Outcome.EFFECTIVE : PropertyMatrix.Outcome.INEFFECTIVE,
                        verdict.detail()));
            }
        } catch (Exception e) {
            for (PropertyMatrix.Property property : properties) {
                measurements.add(new Measurement(property, module, null,
                        "这一组配置测不了: " + e));
            }
        }
    }

    /**
     * 期待容器因为这组配置起不来。
     */
    private void measureStartupFailure(String module, PropertyMatrix.Group group,
                                       List<PropertyMatrix.Property> properties, List<Measurement> measurements) {
        try {
            String log = ContainerApp.launchAndCaptureStartupFailure(module, group.args().toArray(String[]::new));
            for (PropertyMatrix.Property property : properties) {
                if (log == null) {
                    measurements.add(new Measurement(property, module, null, "容器居然正常启动成功了"));
                } else {
                    measurements.add(new Measurement(property, module, PropertyMatrix.Outcome.STARTUP_FAILURE,
                            log.contains(property.match())
                                    ? "启动失败，日志里说了原因: " + causes(log)
                                    : "启动失败，但日志里没找到预期的原因: " + tail(log)));
                }
            }
        } catch (Exception e) {
            for (PropertyMatrix.Property property : properties) {
                measurements.add(new Measurement(property, module, null, "启动失败这一组测不了: " + e));
            }
        }
    }

    /**
     * 把实测结论和期望值逐条比对。
     */
    private void assertAll(List<Measurement> measurements) {
        List<String> failures = new ArrayList<>();
        for (Measurement measurement : measurements) {
            PropertyMatrix.Property property = measurement.property();
            if (measurement.outcome() == null) {
                failures.add(property.title() + " 在 " + measurement.module() + " 上没测出来: "
                        + measurement.detail());
                continue;
            }
            if (measurement.outcome() != property.expectedFor(measurement.module())) {
                failures.add(property.title() + " 在 " + measurement.module() + " 上应该是 "
                        + property.expectedFor(measurement.module()).label()
                        + "，实际是 " + measurement.outcome().label()
                        + "（观察到的现象: " + measurement.detail() + "）");
            }
        }
        if (!failures.isEmpty()) {
            fail("配置属性支持矩阵和预期不符：\n  - " + String.join("\n  - ", failures));
        }
    }

    /**
     * 一条属性的实测结论。
     */
    private record Measurement(PropertyMatrix.Property property, String module,
                               PropertyMatrix.Outcome outcome, String detail) {
    }

    /**
     * 把这次测出来的结论写到文件，方便回填 YAML。
     *
     * <p>用 {@code -Dproperty.matrix.record=true} 打开。
     * 每个容器写一个文件，参数化跑三个容器时互不覆盖。</p>
     */
    private static void writeRecord(String module, List<Measurement> measurements) throws Exception {
        if (!Boolean.getBoolean("property.matrix.record")) {
            return;
        }
        List<String> lines = new ArrayList<>();
        for (Measurement measurement : measurements) {
            lines.add(String.join("\t",
                    measurement.property().id(),
                    measurement.module(),
                    measurement.outcome() == null ? "?" : measurement.outcome().label(),
                    measurement.detail() == null ? "" : measurement.detail().replace('\t', ' ').replace('\n', ' ')));
        }
        Path target = Paths.get("target", "property-outcomes-" + module + ".tsv");
        Files.createDirectories(target.getParent());
        Files.write(target, lines, StandardCharsets.UTF_8);
        System.out.println("已把实测结论写到 " + target.toAbsolutePath());
    }

    /**
     * 从启动日志里挑出 {@code Caused by:} 那几行 —— 真正的失败原因都在里面，
     * 堆栈帧反而看不出是哪条配置出的问题。
     */
    private static String causes(String log) {
        if (log == null) {
            return "(没有日志)";
        }
        List<String> causes = new ArrayList<>();
        for (String line : log.split("\n")) {
            if (line.contains("Caused by:")) {
                causes.add(line.strip());
            }
        }
        return causes.isEmpty() ? tail(log) : String.join(" / ", causes);
    }

    private static String tail(String log) {
        if (log == null) {
            return "(没有日志)";
        }
        String[] lines = log.split("\n");
        int from = Math.max(0, lines.length - 12);
        return String.join("\n", List.of(lines).subList(from, lines.length));
    }
}
