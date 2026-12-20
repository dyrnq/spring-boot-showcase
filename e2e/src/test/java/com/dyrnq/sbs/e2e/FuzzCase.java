package com.dyrnq.sbs.e2e;

import java.util.Base64;

/**
 * 差分测试生成的一个请求。
 *
 * @param index    第几个请求（从 0 开始），报问题时用它定位
 * @param family   属于哪一族：multipart / header / request-line
 * @param mutation 具体是哪种畸形，diff 记录里会带出来
 * @param request  原始请求字节
 */
record FuzzCase(int index, String family, String mutation, byte[] request) {

    /**
     * 请求的可读形式：换行和控制字符都显示出来，方便直接贴进 diff 记录。
     *
     * <p>太长就截断 —— 一条 60KB 的请求头贴进报告没人看得下去，
     * 完整字节在 {@link #base64()} 里。</p>
     */
    String readable(int maxLength) {
        String text = escape();
        return text.length() <= maxLength ? text : text.substring(0, maxLength) + "...（共 " + text.length() + " 字符）";
    }

    /**
     * 请求字节的 base64，保证能一字不差地复现。
     */
    String base64() {
        return Base64.getEncoder().encodeToString(request);
    }

    /**
     * 把控制字符显示出来。
     */
    private String escape() {
        StringBuilder sb = new StringBuilder(request.length + 16);
        for (byte b : request) {
            int value = b & 0xFF;
            switch (value) {
                case '\r' -> sb.append("\\r");
                case '\n' -> sb.append("\\n");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (value < 0x20 || value > 0x7E) {
                        sb.append(String.format("\\x%02x", value));
                    } else {
                        sb.append((char) value);
                    }
                }
            }
        }
        return sb.toString();
    }
}
