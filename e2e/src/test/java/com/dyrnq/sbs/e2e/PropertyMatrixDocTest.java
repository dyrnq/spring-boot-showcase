package com.dyrnq.sbs.e2e;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * 检查 README 里那张配置属性支持矩阵表和 {@code property-matrix.yaml} 是不是一致的。
 *
 * <p>表里的结论来自 {@link PropertyMatrix#renderTable()}，e2e 断言也从同一份 YAML 取值，
 * 所以"改了实测结论忘了同步文档"会在 CI 上直接暴露。</p>
 *
 * <p>需要重新生成表格时：{@code mvn -pl e2e test -Dtest=PropertyMatrixDocTest -Dproperty.matrix.write=true}。</p>
 */
class PropertyMatrixDocTest {

    @Test
    void readmeTableMatchesPropertyMatrix() throws Exception {
        PropertyMatrix matrix = PropertyMatrix.load();
        Path readme = locateReadme();
        String content = Files.readString(readme, StandardCharsets.UTF_8);

        int begin = content.indexOf(PropertyMatrix.BEGIN_MARK);
        int end = content.indexOf(PropertyMatrix.END_MARK);
        assertTrue(begin >= 0 && end > begin,
                "README 里找不到配置属性支持矩阵的标记行 " + PropertyMatrix.BEGIN_MARK + " / "
                        + PropertyMatrix.END_MARK + "，当前文件: " + readme.toAbsolutePath());

        String expected = matrix.renderTable();
        String actual = content.substring(begin + PropertyMatrix.BEGIN_MARK.length(), end);

        if (normalize(actual).equals(normalize(expected))) {
            return;
        }

        if (Boolean.getBoolean("property.matrix.write")) {
            String rewritten = content.substring(0, begin + PropertyMatrix.BEGIN_MARK.length())
                    + "\n" + expected
                    + content.substring(end);
            Files.writeString(readme, rewritten, StandardCharsets.UTF_8);
            System.out.println("已按 property-matrix.yaml 重写 " + readme.toAbsolutePath());
            return;
        }

        fail("README 里的配置属性支持矩阵表和 e2e/src/test/resources/property-matrix.yaml 不一致。"
                + "请把下面这段替换掉 " + readme.toAbsolutePath() + " 里 "
                + PropertyMatrix.BEGIN_MARK + " 和 " + PropertyMatrix.END_MARK + " 之间的内容：\n\n"
                + expected);
    }

    /**
     * 逐行去掉行尾空白再比较，避免换行符和行尾空格造成假失败。
     */
    private static String normalize(String text) {
        StringBuilder sb = new StringBuilder();
        for (String line : text.split("\n", -1)) {
            if (sb.length() > 0) {
                sb.append('\n');
            }
            sb.append(line.stripTrailing());
        }
        return sb.toString().trim();
    }

    /**
     * 定位仓库根目录的 README：surefire 的工作目录是 e2e 模块目录，IDE 里通常是仓库根目录。
     */
    private static Path locateReadme() {
        Path fromModule = Paths.get("..", "README.md");
        if (Files.isRegularFile(fromModule)) {
            return fromModule;
        }
        Path fromRoot = Paths.get("README.md");
        if (Files.isRegularFile(fromRoot)) {
            return fromRoot;
        }
        throw new IllegalStateException("找不到 README.md（工作目录: " + Paths.get("").toAbsolutePath() + "）");
    }
}
