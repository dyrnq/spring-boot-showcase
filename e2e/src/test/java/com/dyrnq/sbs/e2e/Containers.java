package com.dyrnq.sbs.e2e;

import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 三个容器模块的名字和筛选逻辑，各测试类共用。
 */
final class Containers {

    static final List<String> ALL = List.of("tomcat", "jetty", "undertow");

    private Containers() {
    }

    /**
     * 当前要测的容器。
     *
     * <p>用 {@code -De2e.container=tomcat,jetty} 只跑指定的容器，CI 里按容器拆成 matrix job。</p>
     */
    static Stream<String> stream() {
        String selected = System.getProperty("e2e.container", System.getenv("E2E_CONTAINER"));
        List<String> selectedModules = (selected == null || selected.isBlank())
                ? ALL
                : Stream.of(selected.split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList();

        for (String module : selectedModules) {
            assertTrue(ALL.contains(module), "未知的容器模块: " + module);
        }
        return selectedModules.stream();
    }
}
