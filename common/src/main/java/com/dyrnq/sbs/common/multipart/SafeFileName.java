package com.dyrnq.sbs.common.multipart;

/**
 * 客户端提交文件名的清洗工具。
 *
 * <p>{@code MultipartFile#getOriginalFilename()} 的取值完全由客户端控制，可能是
 * {@code ../../etc/passwd} 这样的路径片段。直接把它拼到落盘路径上就会形成路径穿越，
 * 所以这里统一把「带路径分隔符」或「指向目录」的文件名判定为非法，由调用方转成 400。</p>
 */
public final class SafeFileName {

    private SafeFileName() {
    }

    /**
     * 校验并返回一个可以直接用于落盘的文件名。
     *
     * @param originalFileName 客户端提交的文件名，允许为 {@code null}
     * @return 不含任何路径片段的文件名
     * @throws InvalidFileNameException 文件名为空、包含路径分隔符或指向目录时抛出
     */
    public static String sanitize(String originalFileName) {
        if (originalFileName == null || originalFileName.isBlank()) {
            throw new InvalidFileNameException("文件名不能为空");
        }
        String name = originalFileName.trim();
        if (name.indexOf('/') >= 0 || name.indexOf('\\') >= 0 || name.indexOf('\0') >= 0) {
            throw new InvalidFileNameException("文件名不能包含路径分隔符: " + originalFileName);
        }
        if (".".equals(name) || "..".equals(name)) {
            throw new InvalidFileNameException("文件名不能是目录引用: " + originalFileName);
        }
        return name;
    }
}
