package com.dyrnq.sbs.common.multipart;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;

/**
 * 存储的文件不存在或不可读，统一返回 404 而不是 500。
 */
@ResponseStatus(HttpStatus.NOT_FOUND)
public class StoredFileNotFoundException extends RuntimeException {

    public StoredFileNotFoundException(String message) {
        super(message);
    }
}
