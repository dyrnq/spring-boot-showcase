package com.dyrnq.sbs.httpclient;

import com.dyrnq.sbs.multipart.MultipartResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URI;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.LinkedHashMap;
import java.util.Map;

public class MultipartPostExample {

    private static final Logger log = LoggerFactory.getLogger(MultipartPostExample.class);

    public static void main(String[] args) {
        URI uri = URI.create("http://127.0.0.1:5588/upload-part"); // 替换为您的目标 URL
        Path file = Paths.get("/tmp/random_file_14581"); // 替换为您的文件路径

        Map<String, String> textFields = new LinkedHashMap<>();
        textFields.put("token", "my_token中文");
        textFields.put("sign", "my_sign");

        try {
            MultipartResponse response = HttpClient5MultipartClient.postMultipart(uri, "file", file, textFields);

            System.out.println("Response Code: " + response.status());
            System.out.println("Response Body: " + response.body());
        } catch (Exception e) {
            log.error(e.getMessage(), e);
        }
    }
}
