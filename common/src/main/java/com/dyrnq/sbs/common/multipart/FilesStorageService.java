package com.dyrnq.sbs.common.multipart;

import org.springframework.core.io.Resource;
import org.springframework.web.multipart.MultipartFile;

import java.nio.file.Path;
import java.util.stream.Stream;

public interface FilesStorageService {
    void init();

    /**
     * 保存文件，同名文件已存在时抛出异常。
     */
    void save(MultipartFile file);

    /**
     * 保存文件（同名覆盖），返回落盘后的绝对路径。
     */
    Path store(MultipartFile file);

    Resource load(String filename);

    boolean delete(String filename);

    void deleteAll();

    Stream<Path> loadAll();
}
