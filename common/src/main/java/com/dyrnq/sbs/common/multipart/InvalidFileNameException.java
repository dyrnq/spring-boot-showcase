package com.dyrnq.sbs.common.multipart;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;

/**
 * 非法文件名（为空、包含路径分隔符、指向目录等）。
 *
 * <p>统一返回 400，避免把客户端可控的文件名直接拼进落盘路径。</p>
 */
@ResponseStatus(HttpStatus.BAD_REQUEST)
public class InvalidFileNameException extends RuntimeException {

    public InvalidFileNameException(String message) {
        super(message);
    }
}
