package com.dyrnq.sbs.common.multipart;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;

/**
 * multipart 请求的统一错误处理。
 *
 * <p>Spring 的 {@code DefaultHandlerExceptionResolver} 并不处理 {@link MultipartException}，
 * 而三个容器拦截"multipart 解析失败"的时机还不一样：</p>
 *
 * <ul>
 *   <li>tomcat / jetty 在容器层就把请求挡下来了，返回 400；</li>
 *   <li>undertow 是把异常一路抛到 Spring 才发现，结果变成 500。</li>
 * </ul>
 *
 * <p>客户端上传被截断、part 头超限都属于客户端错误，这里统一收敛成 400，
 * 超出大小限制统一收敛成 413，让三个容器的对外表现一致，
 * 同时避免 Tomcat 的 part 头超限被当成服务端错误报 500。</p>
 */
@RestControllerAdvice
public class MultipartExceptionAdvice {

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<ResponseMessage> handleMaxUploadSizeExceeded(MaxUploadSizeExceededException e) {
        return tooLarge(e);
    }

    @ExceptionHandler(MultipartException.class)
    public ResponseEntity<ResponseMessage> handleMultipartException(MultipartException e) {
        // 某些容器把"超出大小限制"包在 MultipartException 里，这里再判一次，避免误报 400
        if (hasCause(e, MaxUploadSizeExceededException.class)) {
            return tooLarge(e);
        }
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(new ResponseMessage("multipart 请求解析失败: " + e.getMessage()));
    }

    /**
     * 非法文件名统一返回 400 和同一套响应体。
     *
     * <p>{@code FilesController#getFile} 没有自己兜住这个异常，
     * 没有这里的兜底就会落到 Spring 默认的错误页上，
     * 和 {@code deleteFile} 返回的响应体对不上。</p>
     */
    @ExceptionHandler(InvalidFileNameException.class)
    public ResponseEntity<ResponseMessage> handleInvalidFileName(InvalidFileNameException e) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(new ResponseMessage(e.getMessage()));
    }

    private ResponseEntity<ResponseMessage> tooLarge(Throwable e) {
        return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE)
                .body(new ResponseMessage("上传内容超过大小限制: " + e.getMessage()));
    }

    private static boolean hasCause(Throwable throwable, Class<? extends Throwable> type) {
        Throwable current = throwable;
        while (current != null) {
            if (type.isInstance(current)) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }
}
