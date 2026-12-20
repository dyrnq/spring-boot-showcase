package com.dyrnq.sbs.e2e;

import java.util.List;
import java.util.Map;

/**
 * 同一份请求发给三个容器得到的结果。
 *
 * @param testCase 这次发的是什么请求
 * @param outcomes 三个容器各自的反应，key 是容器模块名
 */
record FuzzObservation(FuzzCase testCase, Map<String, FuzzOutcome> outcomes) {

    /**
     * 三个状态码拼成的签名，顺序固定 tomcat / jetty / undertow。
     *
     * <p>比如 {@code 200/400/400}：tomcat 收了，jetty 和 undertow 拒了。
     * 状态码是 0 表示那个容器压根没回。</p>
     */
    String signature() {
        List<String> parts = BehaviorMatrix.CONTAINERS.stream()
                .map(module -> String.valueOf(statusOf(module)))
                .toList();
        return String.join("/", parts);
    }

    /**
     * 某个容器的状态码；没记录到就按 0（没有响应）算。
     */
    int statusOf(String module) {
        FuzzOutcome outcome = outcomes.get(module);
        return outcome == null ? FuzzOutcome.NO_RESPONSE : outcome.status();
    }

    /**
     * 三个容器是不是给了同一个状态码。
     */
    boolean agreed() {
        int first = statusOf(BehaviorMatrix.CONTAINERS.get(0));
        for (String module : BehaviorMatrix.CONTAINERS) {
            if (statusOf(module) != first) {
                return false;
            }
        }
        return true;
    }

    /**
     * 有没有容器出现 5xx 或者压根没响应。
     *
     * <p>三家一致地 500 也算 —— 那说明这个畸形请求把应用打挂了，一样是问题。</p>
     */
    boolean anomalous() {
        for (String module : BehaviorMatrix.CONTAINERS) {
            FuzzOutcome outcome = outcomes.get(module);
            if (outcome == null) {
                return true;
            }
            if (outcome.status() >= 500 || FuzzOutcome.KIND_SILENT.equals(outcome.kind())) {
                return true;
            }
        }
        return false;
    }

    /**
     * 算不算一条"发现"。
     *
     * <p>两个条件满足其一就算：三个状态码不全相等（容器之间有差异），
     * 或者出现了 5xx / 没有响应（有容器出问题了）。</p>
     */
    boolean flagged() {
        return !agreed() || anomalous();
    }

    /**
     * 这个发现的类型：{@code 差异} 或者 {@code 异常}。
     */
    String kind() {
        return agreed() ? "异常" : "差异";
    }
}
