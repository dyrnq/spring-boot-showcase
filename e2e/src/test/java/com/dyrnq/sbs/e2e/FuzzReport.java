package com.dyrnq.sbs.e2e;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 差分测试的结果汇总和报告。
 *
 * <p>报告写在 {@code e2e/target/fuzz-diffs/}，不进版本库 ——
 * 它是"这次跑出来什么"的现场记录，不是结论；结论要人工看过之后
 * 才回填进 {@code fuzz-known-differences.yaml} 或者 {@code behavior-matrix.yaml}。</p>
 */
final class FuzzReport {

    /**
     * 一个签名在本次运行里的汇总。
     *
     * @param signature 三个容器的状态码
     * @param kind      差异 / 异常
     * @param count     出现了多少次
     * @param mutations 哪些畸形方式引起了它
     * @param first     第一次出现时的完整观测
     */
    record Summary(String signature, String kind, int count, Set<String> mutations, FuzzObservation first) {
    }

    private FuzzReport() {
    }

    /**
     * 按签名汇总，只留"发现"（状态码不全相等，或者出现了 5xx / 没有响应）。
     */
    static List<Summary> summarize(List<FuzzObservation> observations) {
        Map<String, Summary> bySignature = new LinkedHashMap<>();
        for (FuzzObservation observation : observations) {
            if (!observation.flagged()) {
                continue;
            }
            String signature = observation.signature();
            Summary existing = bySignature.get(signature);
            if (existing == null) {
                Set<String> mutations = new LinkedHashSet<>();
                mutations.add(observation.testCase().mutation());
                bySignature.put(signature, new Summary(signature, observation.kind(), 1, mutations, observation));
            } else {
                existing.mutations().add(observation.testCase().mutation());
                bySignature.put(signature, new Summary(signature, existing.kind(), existing.count() + 1,
                        existing.mutations(), existing.first()));
            }
        }
        return new ArrayList<>(bySignature.values());
    }

    /**
     * 把报告写到 {@code e2e/target/fuzz-diffs/}。
     *
     * @return 报告文件的路径
     */
    static Path write(List<FuzzObservation> observations, List<Summary> summaries,
                      FuzzKnownDifferences known, long seed, int rounds) throws IOException {
        Path dir = outputDir();
        Files.createDirectories(dir);

        Path report = dir.resolve("report.md");
        Files.writeString(report, renderMarkdown(summaries, known, seed, rounds), StandardCharsets.UTF_8);

        Path details = dir.resolve("observations.tsv");
        Files.writeString(details, renderTsv(observations, known), StandardCharsets.UTF_8);

        return report;
    }

    /**
     * 报告目录：surefire 的工作目录是 e2e 模块目录，IDE 里通常是仓库根目录。
     */
    static Path outputDir() {
        if (Files.isDirectory(Paths.get("src", "test"))) {
            return Paths.get("target", "fuzz-diffs");
        }
        if (Files.isDirectory(Paths.get("e2e"))) {
            return Paths.get("e2e", "target", "fuzz-diffs");
        }
        return Paths.get("target", "fuzz-diffs");
    }

    private static String renderMarkdown(List<Summary> summaries, FuzzKnownDifferences known,
                                         long seed, int rounds) {
        StringBuilder sb = new StringBuilder();
        sb.append("# 差分测试结果\n\n");
        sb.append("- seed: `").append(seed).append("`\n");
        sb.append("- 轮数: ").append(rounds).append("（每个请求发给 3 个容器）\n");
        sb.append("- 发现的种类: ").append(summaries.size()).append("\n\n");

        sb.append("## 签名一览\n\n");
        sb.append("| 签名 | 类型 | 次数 | 畸形方式 | 是否已登记 |\n");
        sb.append("|---|---|---|---|---|\n");
        for (Summary summary : summaries) {
            FuzzKnownDifferences.Known entry = known.get(summary.signature());
            sb.append("| `").append(summary.signature()).append("` | ").append(summary.kind()).append(" | ");
            sb.append(summary.count()).append(" | ");
            sb.append(summary.mutations().isEmpty() ? "-" : String.join("、", summary.mutations())).append(" | ");
            sb.append(entry == null ? "**没有**" : "已登记").append(" |\n");
        }
        sb.append('\n');

        // 清单里登记了、这次一次都没出现的差异 —— 值得看一眼，多半是容器的行为变了
        List<String> missing = known.all().stream()
                .map(FuzzKnownDifferences.Known::signature)
                .filter(signature -> summaries.stream()
                        .noneMatch(summary -> summary.signature().equals(signature)))
                .toList();
        if (!missing.isEmpty()) {
            sb.append("## 清单里登记了、这次没出现\n\n");
            sb.append("这些差异这次一次都没撞上。换了 seed 或轮数时是正常的，用默认 seed 时说明容器行为变了。\n\n");
            for (String signature : missing) {
                sb.append("- `").append(signature).append("`：").append(known.get(signature).note()).append('\n');
            }
            sb.append('\n');
        }

        sb.append("## 明细\n\n");
        for (Summary summary : summaries) {
            FuzzKnownDifferences.Known entry = known.get(summary.signature());
            sb.append("### `").append(summary.signature()).append("`（").append(summary.kind())
                    .append("，").append(summary.count()).append(" 次）\n\n");
            if (entry == null) {
                sb.append("**这一条没有登记过，需要人工判断。**\n\n");
            } else {
                sb.append("已登记：").append(entry.note()).append('\n').append('\n');
            }
            renderObservation(sb, summary.first());
        }
        return sb.toString();
    }

    private static void renderObservation(StringBuilder sb, FuzzObservation observation) {
        FuzzCase testCase = observation.testCase();
        sb.append("首个样例：\n\n");
        sb.append("- 第 ").append(testCase.index()).append(" 个请求，畸形方式 `")
                .append(testCase.mutation()).append("`\n");
        sb.append("- 请求：\n\n  ```\n  ").append(testCase.readable(2000)).append("\n  ```\n");
        sb.append("- 请求字节（base64，可原样复现）：\n\n  ```\n  ").append(testCase.base64()).append("\n  ```\n");
        sb.append("- 三个容器的反应：\n\n");
        for (String module : BehaviorMatrix.CONTAINERS) {
            FuzzOutcome outcome = observation.outcomes().get(module);
            if (outcome == null) {
                sb.append("  - ").append(module).append(": （没测到）\n");
                continue;
            }
            sb.append("  - ").append(module).append(": ").append(outcome.status())
                    .append(' ').append(outcome.statusLine())
                    .append("，").append(outcome.kind())
                    .append("，响应体 ").append(outcome.bodyClass());
            if (!outcome.bodySnippet().isBlank()) {
                sb.append(" —— ").append(outcome.bodySnippet());
            }
            sb.append('\n');
        }
        sb.append('\n');
    }

    private static String renderTsv(List<FuzzObservation> observations, FuzzKnownDifferences known) {
        StringBuilder sb = new StringBuilder();
        sb.append("signature\tkind\tmutation\tcaseIndex\tknown\trequest\n");
        for (FuzzObservation observation : observations) {
            if (!observation.flagged()) {
                continue;
            }
            String signature = observation.signature();
            sb.append(signature).append('\t')
                    .append(observation.kind()).append('\t')
                    .append(observation.testCase().mutation()).append('\t')
                    .append(observation.testCase().index()).append('\t')
                    .append(known.contains(signature) ? "yes" : "no").append('\t')
                    .append(oneLine(observation.testCase().readable(400))).append('\n');
        }
        return sb.toString();
    }

    /**
     * TSV 里不能有换行和制表符。
     */
    private static String oneLine(String text) {
        return text.replace("\\", "\\\\").replace("\t", "\\t").replace("\r", "\\r").replace("\n", "\\n");
    }
}
