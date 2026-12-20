package com.dyrnq.sbs.common.controller;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Arrays;

/**
 * 协议层探针端点，用来观察三个容器在 HTTP 语义上的差异。
 *
 * <p>这些端点本身没有业务意义，存在的唯一目的是给容器的行为差异提供可观测的落点：
 * 压缩阈值与 mime-types、条件请求、优雅停机时的在途请求。</p>
 */
@RestController
public class ProtocolProbeController {

    private static final Logger log = LoggerFactory.getLogger(ProtocolProbeController.class);

    /**
     * 固定的时间戳，保证多次请求之间 {@code Last-Modified} 不变，
     * 否则条件请求会一直拿到 200。
     */
    private static final long LAST_MODIFIED = 1700000000000L;

    /**
     * 定长响应体，Content-Type 是 {@code text/plain}。
     *
     * <p>{@code text/plain} 在 Spring Boot 默认的压缩白名单里，用来对比
     * {@code application/octet-stream}（不在白名单里）的压缩行为。</p>
     */
    @GetMapping(value = "/probe/text/{size}", produces = MediaType.TEXT_PLAIN_VALUE)
    public ResponseEntity<byte[]> text(@PathVariable int size) {
        return ResponseEntity.ok().contentType(MediaType.TEXT_PLAIN).body(padding(size));
    }

    /**
     * 定长响应体，Content-Type 是 {@code application/octet-stream}。
     *
     * <p>这个类型不在 Spring Boot 的默认压缩白名单里。</p>
     */
    @GetMapping(value = "/probe/binary/{size}", produces = MediaType.APPLICATION_OCTET_STREAM_VALUE)
    public ResponseEntity<byte[]> binary(@PathVariable int size) {
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_OCTET_STREAM).body(padding(size));
    }

    /**
     * 带 {@code ETag} / {@code Last-Modified} 的响应，用来观察条件请求。
     *
     * <p>条件请求的判断逻辑写在这里，而不是依赖 Spring MVC 的自动处理，
     * 这样三个容器的响应才真的是同一回事，差异只会来自容器本身
     * （比如 304 响应里容器额外带了哪些头）。</p>
     */
    @GetMapping(value = "/probe/etag/{size}", produces = MediaType.APPLICATION_OCTET_STREAM_VALUE)
    public ResponseEntity<byte[]> etag(
            @PathVariable int size,
            @RequestHeader(value = HttpHeaders.IF_NONE_MATCH, required = false) String ifNoneMatch,
            @RequestHeader(value = HttpHeaders.IF_MODIFIED_SINCE, required = false) String ifModifiedSince) {

        String etag = "\"" + size + "-probe\"";
        boolean notModified = etag.equals(ifNoneMatch);
        if (!notModified && ifNoneMatch == null && ifModifiedSince != null) {
            long since = parseHttpDate(ifModifiedSince);
            notModified = since >= LAST_MODIFIED;
        }

        if (notModified) {
            return ResponseEntity.status(HttpStatus.NOT_MODIFIED)
                    .eTag(etag)
                    .lastModified(LAST_MODIFIED)
                    .build();
        }
        return ResponseEntity.ok()
                .eTag(etag)
                .lastModified(LAST_MODIFIED)
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .body(padding(size));
    }

    /**
     * 故意抛异常，用来观察错误响应体里带不带 message 和堆栈。
     *
     * <p>异常消息特意用一个路径里不会出现的字符串，
     * 这样"响应体里出现了它"就只可能是 {@code server.error.include-message} 生效了，
     * 而不是被 {@code server.error.include-path} 默认带的 path 字段蹭到。</p>
     */
    @GetMapping(value = "/probe/boom", produces = MediaType.TEXT_PLAIN_VALUE)
    public String boom() {
        throw new IllegalStateException("sbs-probe-boom");
    }

    /**
     * 慢响应，用来观察优雅停机时在途请求的命运。
     */
    @GetMapping(value = "/probe/slow", produces = MediaType.TEXT_PLAIN_VALUE)
    public ResponseEntity<String> slow(@RequestParam(defaultValue = "1000") long ms) throws InterruptedException {
        log.info("slow probe: sleeping {}ms", ms);
        Thread.sleep(ms);
        return ResponseEntity.ok("slow done after " + ms + "ms");
    }

    private static byte[] padding(int size) {
        byte[] body = new byte[size];
        Arrays.fill(body, (byte) '0');
        return body;
    }

    /**
     * 解析 HTTP 日期头（RFC 1123），解析不了就当没有这个头。
     */
    private static long parseHttpDate(String value) {
        try {
            return ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli();
        } catch (DateTimeParseException e) {
            return Long.MIN_VALUE;
        }
    }
}
