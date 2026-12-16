package com.dyrnq.sbs.common.controller;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class TestController {
    @GetMapping("/ip")
    public ResponseEntity<String> getInfo(HttpServletRequest request) {
        String clientIp = request.getHeader("X-Forwarded-For");
        String protocol = request.getHeader("X-Forwarded-Proto");

        // 创建响应体内容
        String responseBody = "Client IP: " + clientIp + ", Protocol: " + protocol;

        // 创建 HttpHeaders 对象并添加额外的头
        HttpHeaders headers = new HttpHeaders();
        headers.add("X-Custom-Header", "CustomValue");
        addIfPresent(headers, "X-Client-IP", clientIp);
        addIfPresent(headers, "X-Protocol", protocol);
        // 该头用于验证 nginx 的 proxy_hide_header 指令
        addIfPresent(headers, "X-Protocol-Hide", protocol);
        // 经 ForwardedHeaderFilter 处理后的真实来源，用于对比转发头是否生效
        addIfPresent(headers, "X-Remote-Addr", request.getRemoteAddr());
        addIfPresent(headers, "X-Scheme", request.getScheme());

        // 返回 ResponseEntity 并包含头信息
        return ResponseEntity.ok()
                .headers(headers)
                .body(responseBody);
    }

    /**
     * 只在值非空时写入响应头，避免容器在写 null 头时抛异常。
     */
    private static void addIfPresent(HttpHeaders headers, String name, String value) {
        if (value != null) {
            headers.add(name, value);
        }
    }
}
