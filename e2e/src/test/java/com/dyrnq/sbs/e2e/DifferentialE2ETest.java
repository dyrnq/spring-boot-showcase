package com.dyrnq.sbs.e2e;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

/**
 * 差分测试：同一份畸形请求发给三个容器，比对它们的反应。
 *
 * <p>前面那些测试都是"先想好一个场景，再断言三个容器分别应该是什么"——
 * 能覆盖的是<b>已经想到的</b>差异。这个测试反过来：按固定 seed 生成一批畸形请求，
 * 同一份字节发给三个容器，看谁的反应和谁不一样。</p>
 *
 * <p>三件事必须同时成立，这个测试才有意义：</p>
 * <ul>
 *   <li><b>同一份字节</b> —— 三个容器收到的东西必须一模一样，否则比的不是容器；</li>
 *   <li><b>固定 seed</b> —— 同一个 seed 生成同一批请求，发现的问题能原样复现；</li>
 *   <li><b>完整记录</b> —— 每条差异都带着原始请求字节落盘，可以直接重放。</li>
 * </ul>
 *
 * <p>判定标准只有一条：<b>三个状态码不全相等，或者出现了 5xx / 没有响应</b>，
 * 就算一条"发现"。每条发现都必须登记在
 * {@code e2e/src/test/resources/fuzz-known-differences.yaml} 里，
 * 没登记的会让 CI 变红 —— 这就是"新发现自动变成回归保护"的地方。</p>
 *
 * <p>这个测试<b>不受 {@code -De2e.container} 影响</b>：差分的前提是三个容器同时在场，
 * 所以 CI 里按容器拆的三个 job 都会各跑一遍完整的差分。</p>
 */
@ExtendWith(ContainerLogDumpExtension.class)
class DifferentialE2ETest {

    /** 单个请求的等待上限。 */
    private static final int SOCKET_TIMEOUT = 3_000;

    /** 每跑多少个请求打印一次进度。 */
    private static final int PROGRESS_EVERY = 1_000;

    @Test
    void 三个容器对同一份畸形请求的反应都在已知清单里() throws Exception {
        assumeFalse(Boolean.getBoolean("fuzz.skip"), "fuzz.skip=true，跳过差分测试");

        long seed = Long.getLong("fuzz.seed", FuzzGenerator.DEFAULT_SEED);
        int rounds = Integer.getInteger("fuzz.rounds", FuzzGenerator.DEFAULT_ROUNDS);
        FuzzKnownDifferences known = FuzzKnownDifferences.load();
        List<FuzzCase> cases = FuzzGenerator.generate(seed, rounds);

        // 差分的前提是三个容器同时在场，所以这里不用 Containers.stream()
        Map<String, ContainerApp> apps = new LinkedHashMap<>();
        for (String module : BehaviorMatrix.CONTAINERS) {
            apps.put(module, ContainerApp.launch(module));
        }

        List<FuzzObservation> observations;
        try {
            observations = run(cases, apps);
        } finally {
            for (ContainerApp app : apps.values()) {
                app.close();
            }
        }

        List<FuzzReport.Summary> summaries = FuzzReport.summarize(observations);
        Path report = FuzzReport.write(observations, summaries, known, seed, rounds);
        System.out.println("差分测试：跑了 " + cases.size() + " 个请求，发现 " + summaries.size() + " 种，报告在 "
                + report.toAbsolutePath());

        // 已登记的差异，类型也得对得上 —— 清单里写"差异"而这次是"异常"，说明清单过期了
        for (FuzzReport.Summary summary : summaries) {
            FuzzKnownDifferences.Known entry = known.get(summary.signature());
            if (entry != null && !entry.kind().equals(summary.kind())) {
                fail("已知差异清单里 " + summary.signature() + " 标的是「" + entry.kind() + "」，"
                        + "这次实际是「" + summary.kind() + "」，清单该更新了。\n" + describe(summary));
            }
        }

        List<FuzzReport.Summary> unknown = summaries.stream()
                .filter(summary -> !known.contains(summary.signature()))
                .toList();
        if (!unknown.isEmpty()) {
            fail(describeUnknown(unknown, report));
        }

        // 反过来也要对得上：清单里登记的差异，这次一次都没出现
        // 用默认 seed 时请求是固定的，所以"没出现"只可能是容器的行为变了
        if (seed == FuzzGenerator.DEFAULT_SEED) {
            List<String> missing = known.all().stream()
                    .map(FuzzKnownDifferences.Known::signature)
                    .filter(signature -> summaries.stream()
                            .noneMatch(summary -> summary.signature().equals(signature)))
                    .toList();
            if (!missing.isEmpty()) {
                fail("已知差异清单里的 " + String.join("、", missing) + " 这次一次都没出现。\n"
                        + "要么是容器的行为变了（那就把这几条从清单里去掉），\n"
                        + "要么是 seed 或者轮数被改过（那就用默认的 seed 和轮数再跑一遍）。");
            }
        }
    }

    /**
     * 把每个请求按同样的字节发给三个容器。
     */
    private static List<FuzzObservation> run(List<FuzzCase> cases, Map<String, ContainerApp> apps) {
        List<FuzzObservation> observations = new ArrayList<>(cases.size());
        for (FuzzCase testCase : cases) {
            Map<String, FuzzOutcome> outcomes = new LinkedHashMap<>();
            for (Map.Entry<String, ContainerApp> entry : apps.entrySet()) {
                byte[] raw = RawHttp.sendBytesAndCloseWrite(entry.getValue().port(), testCase.request(), SOCKET_TIMEOUT);
                outcomes.put(entry.getKey(), FuzzOutcome.of(entry.getKey(), raw));
            }
            observations.add(new FuzzObservation(testCase, outcomes));
            if (testCase.index() > 0 && testCase.index() % PROGRESS_EVERY == 0) {
                System.out.println("差分测试：已跑 " + testCase.index() + " / " + cases.size() + " 个请求");
            }
        }
        return observations;
    }

    /**
     * 没登记过的发现的描述。
     */
    private static String describeUnknown(List<FuzzReport.Summary> unknown, Path report) {
        StringBuilder sb = new StringBuilder();
        sb.append("差分测试发现了 ").append(unknown.size()).append(" 个没有登记过的差异：\n\n");
        for (FuzzReport.Summary summary : unknown) {
            sb.append(describe(summary)).append('\n');
        }
        sb.append("完整报告（含原始请求字节）：").append(report.toAbsolutePath()).append('\n');
        sb.append("\n处理办法：确认是容器之间的真实差异，就登记到 "
                + "e2e/src/test/resources/fuzz-known-differences.yaml 并写清楚为什么；\n");
        sb.append("要是本来就不该这样，那是容器的问题，值得开 issue。");
        return sb.toString();
    }

    /**
     * 一条发现的描述。
     */
    private static String describe(FuzzReport.Summary summary) {
        FuzzObservation observation = summary.first();
        StringBuilder sb = new StringBuilder();
        sb.append("  ").append(summary.signature()).append("（").append(summary.kind())
                .append("，").append(summary.count()).append(" 次）\n");
        sb.append("      畸形方式：").append(String.join("、", summary.mutations())).append('\n');
        sb.append("      请求：").append(observation.testCase().readable(300)).append('\n');
        for (String module : BehaviorMatrix.CONTAINERS) {
            FuzzOutcome outcome = observation.outcomes().get(module);
            sb.append("      ").append(module).append(": ");
            if (outcome == null) {
                sb.append("(没测到)");
            } else {
                sb.append(outcome.status()).append(' ').append(outcome.statusLine())
                        .append("，").append(outcome.kind())
                        .append("，响应体 ").append(outcome.bodyClass());
            }
            sb.append('\n');
        }
        return sb.toString();
    }
}
