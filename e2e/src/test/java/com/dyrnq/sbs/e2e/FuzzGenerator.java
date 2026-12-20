package com.dyrnq.sbs.e2e;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * 差分测试的请求生成器。
 *
 * <p>按固定 seed 生成，同一个 seed 必然生成同一批请求 ——
 * 差分测试发现的问题必须能原样复现。</p>
 *
 * <p>分三族：</p>
 * <ul>
 *   <li>{@code multipart} —— multipart 请求体的边界怎么写；</li>
 *   <li>{@code header} —— 请求头互相冲突；</li>
 *   <li>{@code request-line} —— 请求行本身畸形。</li>
 * </ul>
 *
 * <p>每一族里有若干"畸形方式"，每轮随机挑一种、再随机改几个参数。
 * <b>随机的是参数不是畸形种类</b> —— 这样发现的新差异能追到具体是哪一种畸形引起的，
 * 而不是"某个随机请求出了怪事"。</p>
 */
final class FuzzGenerator {

    /** 固定 seed。同一个 seed 必须生成同一批请求。 */
    static final long DEFAULT_SEED = 20241220L;

    /** 默认轮数。 */
    static final int DEFAULT_ROUNDS = 5000;

    static final String FAMILY_MULTIPART = "multipart";
    static final String FAMILY_HEADER = "header";
    static final String FAMILY_REQUEST_LINE = "request-line";

    private static final String CRLF = "\r\n";

    /**
     * 请求路径固定成一个真实存在、返回 200 的路径。
     *
     * <p>路径不是这次要随机的东西 —— 随机的是畸形本身。
     * 路径要是也随机，映射得到和映射不到的路径会给出 200 和 404 两种基线，
     * 同一个畸形就会算出两个签名，差异清单就被路径噪声撑爆了。</p>
     */
    private static final String FIXED_PATH = "/get";

    private FuzzGenerator() {
    }

    /**
     * 生成一批请求。
     *
     * @param seed   随机种子
     * @param rounds 生成多少个请求
     */
    static List<FuzzCase> generate(long seed, int rounds) {
        Random random = new Random(seed);
        List<List<Mutation>> families = List.of(MULTIPART, HEADER, REQUEST_LINE);
        String[] familyNames = {FAMILY_MULTIPART, FAMILY_HEADER, FAMILY_REQUEST_LINE};
        List<FuzzCase> cases = new ArrayList<>(rounds);
        for (int i = 0; i < rounds; i++) {
            // 家族轮流来，保证每一族都跑到；族内再随机挑一种畸形
            int familyIndex = i % families.size();
            List<Mutation> mutations = families.get(familyIndex);
            Mutation mutation = mutations.get(random.nextInt(mutations.size()));
            cases.add(new FuzzCase(i, familyNames[familyIndex], mutation.name(),
                    mutation.body().apply(random, i)));
        }
        return cases;
    }

    // ------------------------------------------------------------------
    // multipart 一族
    // ------------------------------------------------------------------

    private static final List<Mutation> MULTIPART = List.of(
            new Mutation("multipart-valid", FuzzGenerator::validMultipart),
            new Mutation("multipart-missing-closing", FuzzGenerator::missingClosingBoundary),
            new Mutation("multipart-delimiter-in-content", FuzzGenerator::delimiterInContent),
            new Mutation("multipart-quoted-boundary", FuzzGenerator::quotedBoundary),
            new Mutation("multipart-no-boundary-param", FuzzGenerator::noBoundaryParam),
            new Mutation("multipart-empty-boundary", FuzzGenerator::emptyBoundary),
            new Mutation("multipart-missing-disposition", FuzzGenerator::missingDisposition),
            new Mutation("multipart-unquoted-filename", FuzzGenerator::unquotedFilename),
            new Mutation("multipart-duplicate-disposition", FuzzGenerator::duplicateDisposition),
            new Mutation("multipart-lower-case-headers", FuzzGenerator::lowerCasePartHeaders),
            new Mutation("multipart-closing-one-dash", FuzzGenerator::closingOneDash),
            new Mutation("multipart-closing-trailing-space", FuzzGenerator::closingTrailingSpace),
            new Mutation("multipart-no-crlf-before-closing", FuzzGenerator::noCrlfBeforeClosing),
            new Mutation("multipart-content-length-short", FuzzGenerator::contentLengthShort),
            new Mutation("multipart-content-length-long", FuzzGenerator::contentLengthLong),
            new Mutation("multipart-part-header-no-colon", FuzzGenerator::partHeaderNoColon),
            new Mutation("multipart-content-type-variants", FuzzGenerator::contentTypeVariants),
            new Mutation("multipart-empty-file-part", FuzzGenerator::emptyFilePart),
            new Mutation("multipart-many-parts", FuzzGenerator::manyParts));

    private static byte[] validMultipart(Random random, int index) {
        String boundary = "----SbsFuzz" + randomText(random, 12);
        byte[] body = multipartBody(boundary, List.of(
                textPart(boundary, "token", randomText(random, 8)),
                filePart(boundary, "file", uniqueName(index, random), randomText(random, random.nextInt(64)))), true);
        return multipartRequest("multipart/form-data; boundary=" + boundary, body, null);
    }

    private static byte[] missingClosingBoundary(Random random, int index) {
        String boundary = "----SbsFuzz" + randomText(random, 12);
        byte[] body = multipartBody(boundary, List.of(
                textPart(boundary, "token", randomText(random, 8)),
                filePart(boundary, "file", uniqueName(index, random), randomText(random, 32))), false);
        return multipartRequest("multipart/form-data; boundary=" + boundary, body, null);
    }

    private static byte[] delimiterInContent(Random random, int index) {
        String boundary = "----SbsFuzz" + randomText(random, 12);
        // 文件内容里塞一整行分隔符，容器会当成新 part 的开头
        String content = randomText(random, 16) + CRLF + "--" + boundary + CRLF + "Content-Disposition: form-data; name=\"x\"" + CRLF;
        byte[] body = multipartBody(boundary, List.of(
                filePart(boundary, "file", uniqueName(index, random), content)), true);
        return multipartRequest("multipart/form-data; boundary=" + boundary, body, null);
    }

    private static byte[] quotedBoundary(Random random, int index) {
        String boundary = "----SbsFuzz" + randomText(random, 12);
        byte[] body = multipartBody(boundary, List.of(
                filePart(boundary, "file", uniqueName(index, random), randomText(random, 32))), true);
        return multipartRequest("multipart/form-data; boundary=\"" + boundary + "\"", body, null);
    }

    private static byte[] noBoundaryParam(Random random, int index) {
        String boundary = "----SbsFuzz" + randomText(random, 12);
        byte[] body = multipartBody(boundary, List.of(
                filePart(boundary, "file", uniqueName(index, random), randomText(random, 32))), true);
        return multipartRequest("multipart/form-data", body, null);
    }

    private static byte[] emptyBoundary(Random random, int index) {
        String boundary = "----SbsFuzz" + randomText(random, 12);
        byte[] body = multipartBody(boundary, List.of(
                filePart(boundary, "file", uniqueName(index, random), randomText(random, 32))), true);
        return multipartRequest("multipart/form-data; boundary=", body, null);
    }

    private static byte[] missingDisposition(Random random, int index) {
        String boundary = "----SbsFuzz" + randomText(random, 12);
        byte[] body = multipartBody(boundary, List.of(
                part(boundary, List.of("Content-Type: application/octet-stream"), randomText(random, 32))), true);
        return multipartRequest("multipart/form-data; boundary=" + boundary, body, null);
    }

    private static byte[] unquotedFilename(Random random, int index) {
        String boundary = "----SbsFuzz" + randomText(random, 12);
        String filename = uniqueName(index, random);
        byte[] body = multipartBody(boundary, List.of(
                part(boundary, List.of(
                        "Content-Disposition: form-data; name=\"file\"; filename=" + filename,
                        "Content-Type: application/octet-stream"), randomText(random, 32))), true);
        return multipartRequest("multipart/form-data; boundary=" + boundary, body, null);
    }

    private static byte[] duplicateDisposition(Random random, int index) {
        String boundary = "----SbsFuzz" + randomText(random, 12);
        String filename = uniqueName(index, random);
        byte[] body = multipartBody(boundary, List.of(
                part(boundary, List.of(
                        "Content-Disposition: form-data; name=\"file\"; filename=\"" + filename + "\"",
                        "Content-Disposition: form-data; name=\"file\"; filename=\"other-" + filename + "\"",
                        "Content-Type: application/octet-stream"), randomText(random, 32))), true);
        return multipartRequest("multipart/form-data; boundary=" + boundary, body, null);
    }

    private static byte[] lowerCasePartHeaders(Random random, int index) {
        String boundary = "----SbsFuzz" + randomText(random, 12);
        byte[] body = multipartBody(boundary, List.of(
                part(boundary, List.of(
                        "content-disposition: form-data; name=\"file\"; filename=\"" + uniqueName(index, random) + "\"",
                        "content-type: application/octet-stream"), randomText(random, 32))), true);
        return multipartRequest("multipart/form-data; boundary=" + boundary, body, null);
    }

    private static byte[] closingOneDash(Random random, int index) {
        String boundary = "----SbsFuzz" + randomText(random, 12);
        StringBuilder sb = new StringBuilder();
        sb.append(filePart(boundary, "file", uniqueName(index, random), randomText(random, 32)));
        sb.append("-").append(boundary).append("--").append(CRLF);
        return multipartRequest("multipart/form-data; boundary=" + boundary,
                sb.toString().getBytes(StandardCharsets.UTF_8), null);
    }

    private static byte[] closingTrailingSpace(Random random, int index) {
        String boundary = "----SbsFuzz" + randomText(random, 12);
        StringBuilder sb = new StringBuilder();
        sb.append(filePart(boundary, "file", uniqueName(index, random), randomText(random, 32)));
        sb.append("--").append(boundary).append("-- ").append(CRLF);
        return multipartRequest("multipart/form-data; boundary=" + boundary,
                sb.toString().getBytes(StandardCharsets.UTF_8), null);
    }

    private static byte[] noCrlfBeforeClosing(Random random, int index) {
        String boundary = "----SbsFuzz" + randomText(random, 12);
        StringBuilder sb = new StringBuilder();
        // part 的结尾 CRLF 故意不写，结束边界前面就少了一个 CRLF
        sb.append("--").append(boundary).append(CRLF);
        sb.append("Content-Disposition: form-data; name=\"file\"; filename=\"")
                .append(uniqueName(index, random)).append('"').append(CRLF);
        sb.append("Content-Type: application/octet-stream").append(CRLF);
        sb.append(CRLF).append(randomText(random, 32));
        sb.append("--").append(boundary).append("--").append(CRLF);
        return multipartRequest("multipart/form-data; boundary=" + boundary,
                sb.toString().getBytes(StandardCharsets.UTF_8), null);
    }

    private static byte[] contentLengthShort(Random random, int index) {
        String boundary = "----SbsFuzz" + randomText(random, 12);
        byte[] body = multipartBody(boundary, List.of(
                filePart(boundary, "file", uniqueName(index, random), randomText(random, 32))), true);
        int declared = Math.max(1, body.length - (1 + random.nextInt(32)));
        return multipartRequest("multipart/form-data; boundary=" + boundary, body, declared);
    }

    private static byte[] contentLengthLong(Random random, int index) {
        String boundary = "----SbsFuzz" + randomText(random, 12);
        byte[] body = multipartBody(boundary, List.of(
                filePart(boundary, "file", uniqueName(index, random), randomText(random, 32))), true);
        return multipartRequest("multipart/form-data; boundary=" + boundary, body, body.length + 1 + random.nextInt(128));
    }

    private static byte[] partHeaderNoColon(Random random, int index) {
        String boundary = "----SbsFuzz" + randomText(random, 12);
        byte[] body = multipartBody(boundary, List.of(
                part(boundary, List.of(
                        "Content-Disposition: form-data; name=\"file\"; filename=\"" + uniqueName(index, random) + "\"",
                        "X-Broken-Header",
                        "Content-Type: application/octet-stream"), randomText(random, 32))), true);
        return multipartRequest("multipart/form-data; boundary=" + boundary, body, null);
    }

    private static byte[] contentTypeVariants(Random random, int index) {
        String boundary = "----SbsFuzz" + randomText(random, 12);
        byte[] body = multipartBody(boundary, List.of(
                filePart(boundary, "file", uniqueName(index, random), randomText(random, 32))), true);
        List<String> variants = List.of(
                "multipart/form-data;boundary=" + boundary,
                "multipart/form-data; boundary=" + boundary + " ",
                "multipart/form-data; boundary=" + boundary + "; charset=UTF-8",
                "multipart/form-data; BOUNDARY=" + boundary,
                "multipart/mixed; boundary=" + boundary,
                "MULTIPART/FORM-DATA; BOUNDARY=" + boundary);
        return multipartRequest(variants.get(random.nextInt(variants.size())), body, null);
    }

    private static byte[] emptyFilePart(Random random, int index) {
        String boundary = "----SbsFuzz" + randomText(random, 12);
        byte[] body = multipartBody(boundary, List.of(
                filePart(boundary, "file", uniqueName(index, random), "")), true);
        return multipartRequest("multipart/form-data; boundary=" + boundary, body, null);
    }

    private static byte[] manyParts(Random random, int index) {
        String boundary = "----SbsFuzz" + randomText(random, 12);
        List<String> parts = new ArrayList<>();
        int count = 3 + random.nextInt(6);
        for (int i = 0; i < count; i++) {
            parts.add(textPart(boundary, "field" + i, randomText(random, 8)));
        }
        parts.add(filePart(boundary, "file", uniqueName(index, random), randomText(random, 32)));
        byte[] body = multipartBody(boundary, parts, true);
        return multipartRequest("multipart/form-data; boundary=" + boundary, body, null);
    }

    // ------------------------------------------------------------------
    // 请求头一族
    // ------------------------------------------------------------------

    private static final List<Mutation> HEADER = List.of(
            new Mutation("header-duplicate-host-same", FuzzGenerator::duplicateHostSame),
            new Mutation("header-duplicate-host-different", FuzzGenerator::duplicateHostDifferent),
            new Mutation("header-cl-and-te", FuzzGenerator::contentLengthAndTransferEncoding),
            new Mutation("header-duplicate-cl-same", FuzzGenerator::duplicateContentLengthSame),
            new Mutation("header-duplicate-cl-different", FuzzGenerator::duplicateContentLengthDifferent),
            new Mutation("header-te-unknown", FuzzGenerator::unknownTransferEncoding),
            new Mutation("header-te-chunked-twice", FuzzGenerator::chunkedTwice),
            new Mutation("header-expect-100", FuzzGenerator::expect100),
            new Mutation("header-name-with-space", FuzzGenerator::nameWithSpace),
            new Mutation("header-name-with-control", FuzzGenerator::nameWithControlChar),
            new Mutation("header-obs-fold", FuzzGenerator::obsFold),
            new Mutation("header-long-value", FuzzGenerator::longHeaderValue),
            new Mutation("header-empty-name", FuzzGenerator::emptyHeaderName),
            new Mutation("header-line-without-colon", FuzzGenerator::lineWithoutColon),
            new Mutation("header-duplicate-connection", FuzzGenerator::duplicateConnection),
            new Mutation("header-cl-not-a-number", FuzzGenerator::contentLengthNotANumber),
            new Mutation("header-cl-negative", FuzzGenerator::contentLengthNegative),
            new Mutation("header-cl-plus", FuzzGenerator::contentLengthPlus),
            new Mutation("header-cl-spaces", FuzzGenerator::contentLengthWithSpaces),
            new Mutation("header-many-headers", FuzzGenerator::manyHeaders),
            new Mutation("header-duplicate-content-type", FuzzGenerator::duplicateContentType),
            new Mutation("header-name-trailing-space", FuzzGenerator::nameWithTrailingSpace),
            new Mutation("header-uppercase-name", FuzzGenerator::uppercaseName),
            new Mutation("header-chunked-body", FuzzGenerator::chunkedBody));

    private static byte[] duplicateHostSame(Random random, int index) {
        return plainGet(random, List.of("Host: 127.0.0.1"));
    }

    private static byte[] duplicateHostDifferent(Random random, int index) {
        return plainGet(random, List.of("Host: example.com"));
    }

    private static byte[] contentLengthAndTransferEncoding(Random random, int index) {
        byte[] chunked = chunkedBody(randomText(random, 16));
        return plainGet(random, List.of(
                "Content-Length: " + chunked.length,
                "Transfer-Encoding: chunked"), chunked);
    }

    private static byte[] duplicateContentLengthSame(Random random, int index) {
        byte[] body = randomText(random, 8).getBytes(StandardCharsets.UTF_8);
        return plainGet(random, List.of(
                "Content-Length: " + body.length,
                "Content-Length: " + body.length), body);
    }

    private static byte[] duplicateContentLengthDifferent(Random random, int index) {
        byte[] body = randomText(random, 8).getBytes(StandardCharsets.UTF_8);
        return plainGet(random, List.of(
                "Content-Length: " + body.length,
                "Content-Length: " + (body.length + 1 + random.nextInt(8))), body);
    }

    private static byte[] unknownTransferEncoding(Random random, int index) {
        byte[] body = randomText(random, 8).getBytes(StandardCharsets.UTF_8);
        return plainGet(random, List.of("Transfer-Encoding: gzip"), body);
    }

    private static byte[] chunkedTwice(Random random, int index) {
        byte[] chunked = chunkedBody(randomText(random, 16));
        return plainGet(random, List.of("Transfer-Encoding: chunked, chunked"), chunked);
    }

    private static byte[] expect100(Random random, int index) {
        byte[] body = randomText(random, 8).getBytes(StandardCharsets.UTF_8);
        return plainGet(random, List.of(
                "Expect: 100-continue",
                "Content-Length: " + body.length), body);
    }

    private static byte[] nameWithSpace(Random random, int index) {
        return plainGet(random, List.of("X Bad Name: value"));
    }

    private static byte[] nameWithControlChar(Random random, int index) {
        return plainGet(random, List.of("X-Bad\u0001Name: value"));
    }

    private static byte[] obsFold(Random random, int index) {
        return plainGet(random, List.of("X-Folded: first" + CRLF + "  second"));
    }

    private static byte[] longHeaderValue(Random random, int index) {
        int length = 1000 + random.nextInt(60000);
        return plainGet(random, List.of("X-Long: " + "p".repeat(length)));
    }

    private static byte[] emptyHeaderName(Random random, int index) {
        return plainGet(random, List.of(": value"));
    }

    private static byte[] lineWithoutColon(Random random, int index) {
        return plainGet(random, List.of("X-No-Colon"));
    }

    private static byte[] duplicateConnection(Random random, int index) {
        return plainGet(random, List.of("Connection: keep-alive"));
    }

    private static byte[] contentLengthNotANumber(Random random, int index) {
        byte[] body = randomText(random, 8).getBytes(StandardCharsets.UTF_8);
        return plainGet(random, List.of("Content-Length: abc"), body);
    }

    private static byte[] contentLengthNegative(Random random, int index) {
        byte[] body = randomText(random, 8).getBytes(StandardCharsets.UTF_8);
        return plainGet(random, List.of("Content-Length: -1"), body);
    }

    private static byte[] contentLengthPlus(Random random, int index) {
        byte[] body = randomText(random, 8).getBytes(StandardCharsets.UTF_8);
        return plainGet(random, List.of("Content-Length: +" + body.length), body);
    }

    private static byte[] contentLengthWithSpaces(Random random, int index) {
        byte[] body = randomText(random, 8).getBytes(StandardCharsets.UTF_8);
        return plainGet(random, List.of("Content-Length:   " + body.length + "  "), body);
    }

    private static byte[] manyHeaders(Random random, int index) {
        int count = 5 + random.nextInt(45);
        List<String> headers = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            headers.add("X-Random-" + i + ": " + randomText(random, 8));
        }
        return plainGet(random, headers);
    }

    private static byte[] duplicateContentType(Random random, int index) {
        return plainGet(random, List.of(
                "Content-Type: text/plain",
                "Content-Type: application/json"));
    }

    private static byte[] nameWithTrailingSpace(Random random, int index) {
        return plainGet(random, List.of("X-Name : value"));
    }

    private static byte[] uppercaseName(Random random, int index) {
        return plainGet(random, List.of("X-UPPERCASE: value"));
    }

    private static byte[] chunkedBody(Random random, int index) {
        return plainGet(random, List.of("Transfer-Encoding: chunked"), chunkedBody(randomText(random, 16)));
    }

    // ------------------------------------------------------------------
    // 请求行一族
    // ------------------------------------------------------------------

    private static final List<Mutation> REQUEST_LINE = List.of(
            new Mutation("request-line-random-method", FuzzGenerator::randomMethod),
            new Mutation("request-line-lowercase-method", FuzzGenerator::lowercaseMethod),
            new Mutation("request-line-method-with-space", FuzzGenerator::methodWithSpace),
            new Mutation("request-line-method-with-control", FuzzGenerator::methodWithControlChar),
            new Mutation("request-line-uri-with-space", FuzzGenerator::uriWithSpace),
            new Mutation("request-line-uri-long", FuzzGenerator::uriTooLong),
            new Mutation("request-line-utf8-path", FuzzGenerator::utf8Path),
            new Mutation("request-line-version-2.0", FuzzGenerator::version20),
            new Mutation("request-line-version-0.9", FuzzGenerator::version09),
            new Mutation("request-line-version-1.2", FuzzGenerator::version12),
            new Mutation("request-line-version-garbage", FuzzGenerator::versionGarbage),
            new Mutation("request-line-no-version", FuzzGenerator::noVersion),
            new Mutation("request-line-three-tokens", FuzzGenerator::threeTokens),
            new Mutation("request-line-double-slash", FuzzGenerator::doubleSlash),
            new Mutation("request-line-encoded-dotdot", FuzzGenerator::encodedDotDot),
            new Mutation("request-line-backslash", FuzzGenerator::backslash),
            new Mutation("request-line-absolute-uri", FuzzGenerator::absoluteUri),
            new Mutation("request-line-fragment", FuzzGenerator::fragment),
            new Mutation("request-line-asterisk", FuzzGenerator::asterisk),
            new Mutation("request-line-empty-uri", FuzzGenerator::emptyUri),
            new Mutation("request-line-bad-percent", FuzzGenerator::badPercent),
            new Mutation("request-line-truncated-percent", FuzzGenerator::truncatedPercent),
            new Mutation("request-line-lf-only", FuzzGenerator::lfOnlyLineEndings),
            new Mutation("request-line-leading-blank", FuzzGenerator::leadingBlankLine));

    private static byte[] randomMethod(Random random, int index) {
        String method = randomText(random, 3 + random.nextInt(6)).toUpperCase(java.util.Locale.ROOT);
        return requestLine(method, FIXED_PATH, "HTTP/1.1", List.of());
    }

    private static byte[] lowercaseMethod(Random random, int index) {
        return requestLine("get", FIXED_PATH, "HTTP/1.1", List.of());
    }

    private static byte[] methodWithSpace(Random random, int index) {
        return requestLine("GET POST", FIXED_PATH, "HTTP/1.1", List.of());
    }

    private static byte[] methodWithControlChar(Random random, int index) {
        return requestLine("GET\u0001", FIXED_PATH, "HTTP/1.1", List.of());
    }

    private static byte[] uriWithSpace(Random random, int index) {
        return requestLine("GET", "/ge t", "HTTP/1.1", List.of());
    }

    private static byte[] uriTooLong(Random random, int index) {
        int length = 1000 + random.nextInt(60000);
        return requestLine("GET", "/" + "u".repeat(length), "HTTP/1.1", List.of());
    }

    private static byte[] utf8Path(Random random, int index) {
        return requestLine("GET", "/中文路径", "HTTP/1.1", List.of());
    }

    private static byte[] version20(Random random, int index) {
        return requestLine("GET", FIXED_PATH, "HTTP/2.0", List.of());
    }

    private static byte[] version09(Random random, int index) {
        return requestLine("GET", FIXED_PATH, "HTTP/0.9", List.of());
    }

    private static byte[] version12(Random random, int index) {
        return requestLine("GET", FIXED_PATH, "HTTP/1.2", List.of());
    }

    private static byte[] versionGarbage(Random random, int index) {
        return requestLine("GET", FIXED_PATH, "HTTP/x.y", List.of());
    }

    private static byte[] noVersion(Random random, int index) {
        // HTTP/0.9 那种只有请求行、没有版本号的写法
        String head = "GET " + FIXED_PATH + CRLF + CRLF;
        return rawRequest(head, new byte[0]);
    }

    private static byte[] threeTokens(Random random, int index) {
        return requestLine("GET", FIXED_PATH, "HTTP/1.1 extra", List.of());
    }

    private static byte[] doubleSlash(Random random, int index) {
        return requestLine("GET", "//get", "HTTP/1.1", List.of());
    }

    private static byte[] encodedDotDot(Random random, int index) {
        return requestLine("GET", "/%2e%2e/get", "HTTP/1.1", List.of());
    }

    private static byte[] backslash(Random random, int index) {
        return requestLine("GET", "/get\\", "HTTP/1.1", List.of());
    }

    private static byte[] absoluteUri(Random random, int index) {
        return requestLine("GET", "http://127.0.0.1/get", "HTTP/1.1", List.of());
    }

    private static byte[] fragment(Random random, int index) {
        return requestLine("GET", "/get#fragment", "HTTP/1.1", List.of());
    }

    private static byte[] asterisk(Random random, int index) {
        return requestLine("OPTIONS", "*", "HTTP/1.1", List.of());
    }

    private static byte[] emptyUri(Random random, int index) {
        return requestLine("GET", "", "HTTP/1.1", List.of());
    }

    private static byte[] badPercent(Random random, int index) {
        return requestLine("GET", "/get%zz", "HTTP/1.1", List.of());
    }

    private static byte[] truncatedPercent(Random random, int index) {
        return requestLine("GET", "/get%", "HTTP/1.1", List.of());
    }

    private static byte[] lfOnlyLineEndings(Random random, int index) {
        String head = "GET " + FIXED_PATH + " HTTP/1.1\n"
                + "Host: 127.0.0.1\n"
                + "Connection: close\n\n";
        return rawRequest(head, new byte[0]);
    }

    private static byte[] leadingBlankLine(Random random, int index) {
        String head = CRLF + "GET " + FIXED_PATH + " HTTP/1.1" + CRLF
                + "Host: 127.0.0.1" + CRLF
                + "Connection: close" + CRLF + CRLF;
        return rawRequest(head, new byte[0]);
    }

    // ------------------------------------------------------------------
    // 拼装零件
    // ------------------------------------------------------------------

    /**
     * 拼一个 GET 请求。
     *
     * @param extraHeaders 插在 {@code Host} 和 {@code Connection} 之间的头
     */
    private static byte[] plainGet(Random random, List<String> extraHeaders) {
        return plainGet(random, extraHeaders, new byte[0]);
    }

    private static byte[] plainGet(Random random, List<String> extraHeaders, byte[] body) {
        List<String> headers = new ArrayList<>();
        headers.add("Host: 127.0.0.1");
        headers.addAll(extraHeaders);
        headers.add("Connection: close");
        return http("GET", FIXED_PATH, "HTTP/1.1", headers, body);
    }

    /**
     * 拼一个请求行 + 请求头。
     */
    private static byte[] requestLine(String method, String target, String version, List<String> headers) {
        List<String> all = new ArrayList<>();
        all.add("Host: 127.0.0.1");
        all.addAll(headers);
        all.add("Connection: close");
        return http(method, target, version, all, new byte[0]);
    }

    private static byte[] http(String method, String target, String version, List<String> headers, byte[] body) {
        StringBuilder head = new StringBuilder();
        head.append(method).append(' ').append(target).append(' ').append(version).append(CRLF);
        for (String header : headers) {
            head.append(header).append(CRLF);
        }
        head.append(CRLF);
        return rawRequest(head.toString(), body);
    }

    private static byte[] rawRequest(String head, byte[] body) {
        byte[] headBytes = head.getBytes(StandardCharsets.UTF_8);
        byte[] result = new byte[headBytes.length + body.length];
        System.arraycopy(headBytes, 0, result, 0, headBytes.length);
        System.arraycopy(body, 0, result, headBytes.length, body.length);
        return result;
    }

    private static byte[] multipartRequest(String contentType, byte[] body, Integer declaredLength) {
        List<String> headers = new ArrayList<>();
        headers.add("Host: 127.0.0.1");
        headers.add("Content-Type: " + contentType);
        headers.add("Content-Length: " + (declaredLength == null ? body.length : declaredLength));
        headers.add("Connection: close");
        return http("POST", "/upload-part", "HTTP/1.1", headers, body);
    }

    private static byte[] multipartBody(String boundary, List<String> parts, boolean closing) {
        StringBuilder sb = new StringBuilder();
        for (String part : parts) {
            sb.append(part);
        }
        if (closing) {
            sb.append("--").append(boundary).append("--").append(CRLF);
        }
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static String part(String boundary, List<String> headers, String content) {
        StringBuilder sb = new StringBuilder();
        sb.append("--").append(boundary).append(CRLF);
        for (String header : headers) {
            sb.append(header).append(CRLF);
        }
        sb.append(CRLF).append(content).append(CRLF);
        return sb.toString();
    }

    private static String textPart(String boundary, String name, String value) {
        return part(boundary, List.of(
                "Content-Disposition: form-data; name=\"" + name + "\"",
                "Content-Type: text/plain; charset=UTF-8"), value);
    }

    private static String filePart(String boundary, String name, String filename, String content) {
        return part(boundary, List.of(
                "Content-Disposition: form-data; name=\"" + name + "\"; filename=\"" + filename + "\"",
                "Content-Type: application/octet-stream"), content);
    }

    /**
     * 每个请求用不同的文件名 —— 同一个名字传第二次会撞上"同名文件不覆盖"，
     * 那会让三个容器的状态取决于之前传过什么，是假差异。
     */
    private static String uniqueName(int index, Random random) {
        return "fuzz-" + index + "-" + randomText(random, 4) + ".txt";
    }

    private static byte[] chunkedBody(String content) {
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        return (Integer.toHexString(bytes.length) + CRLF + content + CRLF + "0" + CRLF + CRLF)
                .getBytes(StandardCharsets.UTF_8);
    }

    private static String randomText(Random random, int length) {
        String alphabet = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789";
        StringBuilder sb = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            sb.append(alphabet.charAt(random.nextInt(alphabet.length())));
        }
        return sb.toString();
    }

    /**
     * 一种畸形方式。
     */
    private record Mutation(String name, Body body) {
    }

    /**
     * 畸形方式要干的事：拿着随机数和一个序号，造出一份请求字节。
     */
    @FunctionalInterface
    private interface Body {
        byte[] apply(Random random, int index);
    }
}
