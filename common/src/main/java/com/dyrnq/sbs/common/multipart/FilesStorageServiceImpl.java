package com.dyrnq.sbs.common.multipart;

import org.springframework.core.io.Resource;
import org.springframework.core.io.UrlResource;
import org.springframework.stereotype.Service;
import org.springframework.util.FileSystemUtils;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.net.MalformedURLException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.stream.Stream;

@Service
public class FilesStorageServiceImpl implements FilesStorageService {

    private final Path root = Paths.get("uploads").toAbsolutePath().normalize();

    @Override
    public void init() {
        try {
            Files.createDirectories(root);
        } catch (IOException e) {
            throw new RuntimeException("Could not initialize folder for upload!");
        }
    }

    @Override
    public void save(MultipartFile file) {
        Path target = resolve(SafeFileName.sanitize(file.getOriginalFilename()));
        try {
            Files.copy(file.getInputStream(), target);
        } catch (FileAlreadyExistsException e) {
            throw new RuntimeException("A file of that name already exists.");
        } catch (IOException e) {
            throw new RuntimeException("Could not store the file: " + target, e);
        }
    }

    @Override
    public Path store(MultipartFile file) {
        Path target = resolve(SafeFileName.sanitize(file.getOriginalFilename()));
        try {
            Files.copy(file.getInputStream(), target, StandardCopyOption.REPLACE_EXISTING);
            return target;
        } catch (IOException e) {
            throw new RuntimeException("Could not store the file: " + target, e);
        }
    }

    @Override
    public Resource load(String filename) {
        Path file = resolve(filename);
        Resource resource;
        try {
            resource = new UrlResource(file.toUri());
        } catch (MalformedURLException e) {
            throw new RuntimeException("Error: " + e.getMessage(), e);
        }
        if (!resource.exists() || !resource.isReadable()) {
            throw new StoredFileNotFoundException("Could not read the file: " + filename);
        }
        return resource;
    }

    @Override
    public boolean delete(String filename) {
        Path file = resolve(filename);
        try {
            return Files.deleteIfExists(file);
        } catch (IOException e) {
            throw new RuntimeException("Error: " + e.getMessage(), e);
        }
    }

    @Override
    public void deleteAll() {
        FileSystemUtils.deleteRecursively(root.toFile());
    }

    @Override
    public Stream<Path> loadAll() {
        try {
            return Files.walk(this.root, 1).filter(path -> !path.equals(this.root)).map(this.root::relativize);
        } catch (IOException e) {
            throw new RuntimeException("Could not load the files!");
        }
    }

    /**
     * 把外部传入的文件名解析为存储根目录下的绝对路径，并阻断路径穿越。
     *
     * <p>文件名里如果带有 {@code ../} 之类的片段，归一化之后就会落到 {@code root} 之外，
     * 这里直接判定为非法。</p>
     *
     * <p>还要挡掉两种「落在 root 里、但不是文件」的情况：</p>
     *
     * <ul>
     *   <li>文件名带路径分隔符：{@code uploads/sub/file} 这种子目录不是本服务建的，
     *       直接按非法文件名处理，避免拿它去试探子目录；</li>
     *   <li>文件名归一化之后就是 root 本身：{@code root.resolve(".").normalize()} 等于
     *       {@code root}，{@code startsWith(root)} 依然成立，于是 {@code DELETE /files/%2e}
     *       会把整个 {@code uploads} 目录当成待删的文件删掉。</li>
     * </ul>
     */
    private Path resolve(String filename) {
        if (filename == null || filename.isBlank()) {
            throw new InvalidFileNameException("文件名不能为空");
        }
        if (filename.indexOf('/') >= 0 || filename.indexOf('\\') >= 0) {
            throw new InvalidFileNameException("文件名不能包含路径分隔符: " + filename);
        }
        Path resolved = root.resolve(filename).normalize();
        if (!resolved.startsWith(root) || resolved.equals(root)) {
            throw new InvalidFileNameException("非法的文件路径: " + filename);
        }
        return resolved;
    }
}
