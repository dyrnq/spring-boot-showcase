package com.dyrnq.sbs.common.controller;

import com.dyrnq.sbs.common.multipart.FilesStorageService;
import org.springframework.boot.CommandLineRunner;
import org.springframework.stereotype.Service;

@Service
public class FilesStorageCommandLineRunner implements CommandLineRunner {

    private final FilesStorageService filesStorageService;

    public FilesStorageCommandLineRunner(FilesStorageService filesStorageService) {
        this.filesStorageService = filesStorageService;
    }

    @Override
    public void run(String... args) throws Exception {
        filesStorageService.init();
    }
}
