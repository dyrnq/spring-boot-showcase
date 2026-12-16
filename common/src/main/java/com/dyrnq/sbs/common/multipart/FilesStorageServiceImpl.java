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
     */
    private Path resolve(String filename) {
        Path resolved = root.resolve(filename).normalize();
        if (!resolved.startsWith(root)) {
            throw new InvalidFileNameException("非法的文件路径: " + filename);
        }
        return resolved;
    }
}
