package com.hmdp.controller;

import com.hmdp.dto.Result;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

@RestController
@RequestMapping("upload")
public class UploadController {
    private static final Set<String> IMAGE_TYPES = Set.of("jpg", "jpeg", "png", "gif", "webp");
    private final Path root;

    public UploadController(@Value("${hmdp.upload-dir}") String directory) {
        this.root = Path.of(directory).toAbsolutePath().normalize();
    }

    @PostMapping("blog")
    public Result uploadImage(@RequestParam("file") MultipartFile image) throws IOException {
        String original = image.getOriginalFilename();
        if (original == null || image.isEmpty() || !original.contains(".")) {
            return Result.fail("请选择图片");
        }
        String extension = original.substring(original.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
        if (!IMAGE_TYPES.contains(extension)) {
            return Result.fail("不支持的图片格式");
        }
        UUID id = UUID.randomUUID();
        String name = "blogs/" + (id.hashCode() & 15) + "/" + ((id.hashCode() >> 4) & 15)
                + "/" + id + "." + extension;
        Path path = root.resolve(name);
        Files.createDirectories(path.getParent());
        image.transferTo(path.toFile());
        return Result.ok("/" + name);
    }

    @GetMapping("/blog/delete")
    public Result deleteBlogImg(@RequestParam("name") String filename) throws IOException {
        String name = filename.replaceFirst("^/(imgs/)?", "");
        if (!name.matches("blogs/[0-9]{1,2}/[0-9]{1,2}/[0-9a-fA-F-]{36}[.](jpg|jpeg|png|gif|webp)")) {
            return Result.fail("错误的文件名称");
        }
        Path file = root.resolve(name);
        if (Files.exists(file) && file.toRealPath().startsWith(root.toRealPath())) {
            Files.deleteIfExists(file);
        }
        return Result.ok();
    }
}
