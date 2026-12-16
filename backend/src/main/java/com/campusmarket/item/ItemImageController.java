package com.campusmarket.item;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Iterator;
import java.util.UUID;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import com.campusmarket.common.Result;
import com.campusmarket.security.MarketPrincipal;

@RestController
public class ItemImageController {
    private final Path directory;
    private final MarketItemService market;
    private final MarketItemMapper items;

    public ItemImageController(MarketItemService market, MarketItemMapper items,
                               @Value("${app.images.directory}") String directory) {
        this.market = market;
        this.items = items;
        this.directory = Path.of(directory).toAbsolutePath().normalize();
    }

    @PostMapping("/api/seller/items/{id}/image")
    @Transactional(rollbackFor = IOException.class)
    public Result<Void> upload(@AuthenticationPrincipal MarketPrincipal seller, @PathVariable long id,
                               @RequestParam("file") MultipartFile file) throws IOException {
        MarketItemMapper.LockedItem item = market.lockOwned(seller.getId(), id);
        MarketItemService.requireState("DRAFT".equals(item.getStatus()), "请在草稿状态上传图片。");
        String extension = extension(file);
        Files.createDirectories(directory);
        String key = UUID.randomUUID() + extension;
        Path target = directory.resolve(key);
        String previous = items.imageKey(id);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                try {
                    if (status == STATUS_COMMITTED && safeKey(previous)) {
                        Files.deleteIfExists(directory.resolve(previous));
                    } else if (status == STATUS_ROLLED_BACK) {
                        Files.deleteIfExists(target);
                    }
                } catch (IOException ignored) {
                    // The database remains the source for the active image.
                }
            }
        });
        file.transferTo(target);
        items.setImage(id, key);
        return Result.ok();
    }

    @GetMapping("/api/items/{id}/image")
    public ResponseEntity<FileSystemResource> image(@PathVariable long id) {
        return resource(items.publicImageKey(id));
    }

    @GetMapping("/api/admin/reviews/{id}/image")
    public ResponseEntity<FileSystemResource> reviewImage(@PathVariable long id) {
        return resource(items.pendingImageKey(id));
    }

    private ResponseEntity<FileSystemResource> resource(String key) {
        if (!safeKey(key) || !Files.isRegularFile(directory.resolve(key))) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "商品图片不存在。");
        }
        /*
         * 【优化-28 · HTTP 缓存】没设置任何缓存头，浏览器每次进集市都要把整页图片重新下载一遍。
         *
         * 但这里的 key 是 UUID（换图就换文件名），内容永不改变 —— 是最理想的强缓存场景：
         *   .cacheControl(CacheControl.maxAge(Duration.ofDays(365)).cachePublic().immutable())
         *   .eTag(key)  // 或直接靠 immutable 省掉 ETag
         * 加上之后第二次访问集市基本零流量。这是"改动两行、效果肉眼可见"的典型优化，
         * 答辩演示时把 Network 面板打开给老师看（从 200 + 几十 KB 变成 304 或 from disk cache），很有说服力。
         *
         * 【这份代码做对的地方，别改】
         *   - extension() 不看文件后缀、也不信 Content-Type，而是用 ImageIO 真读一遍图片头，
         *     这是防"上传 .jpg 实际是可执行文件"的正确姿势；
         *   - safeKey() 用白名单正则校验 key，杜绝了 ../../etc/passwd 这类路径穿越；
         *   - 用 TransactionSynchronization 在事务提交/回滚后清理文件，避免"库里没记录但磁盘留垃圾"。
         * 这三处是这套代码里安全意识最强的部分，改动图片逻辑时别把它们弄丢。
         */
        /*
         * 【优化-28 · 已落地】强缓存。
         *
         * key 是 UUID（换图就换文件名），内容永不改变 —— 这是最理想的 immutable 场景：
         *   max-age=31536000, public, immutable
         * 效果：第一次访问是 200，之后整站图片基本零流量（浏览器直接用磁盘缓存，
         * 连 304 都不用发）。答辩时把 Network 面板打开对比 before/after 很直观。
         *
         * 为什么可以放心 immutable：这个 URL 的语义就是"这张图片的内容"，
         * 换图会生成新的 key → 新的 URL，不存在"同一个 URL 内容变了"的情况。
         * 如果将来改成按 id 覆盖写同名文件，这个头必须去掉，否则用户永远看到旧图。
         *
         * eTag 仍然保留：给不走 Cache-Control 的老客户端（以及 curl 调试）一个协商缓存兜底。
         */
        return ResponseEntity.ok()
                .contentType(key.endsWith(".png") ? MediaType.IMAGE_PNG : MediaType.IMAGE_JPEG)
                .cacheControl(CacheControl.maxAge(Duration.ofDays(365)).cachePublic().immutable())
                .eTag('"' + key + '"')
                .body(new FileSystemResource(directory.resolve(key)));
    }

    private String extension(MultipartFile file) throws IOException {
        try (InputStream stream = file.getInputStream(); ImageInputStream image = ImageIO.createImageInputStream(stream)) {
            if (image != null) {
                Iterator<ImageReader> readers = ImageIO.getImageReaders(image);
                if (readers.hasNext()) {
                    ImageReader reader = readers.next();
                    try {
                        reader.setInput(image, true, true);
                        if (reader.getWidth(0) <= 4000 && reader.getHeight(0) <= 4000) {
                            String format = reader.getFormatName();
                            if ("PNG".equalsIgnoreCase(format)) {
                                return ".png";
                            }
                            if ("JPEG".equalsIgnoreCase(format)) {
                                return ".jpg";
                            }
                        }
                    } finally {
                        reader.dispose();
                    }
                }
            }
        } catch (javax.imageio.IIOException invalid) {
            throw unsupportedImage();
        }
        throw unsupportedImage();
    }

    private ResponseStatusException unsupportedImage() {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, "请上传尺寸不超过 4000 像素的 JPG 或 PNG 图片。");
    }

    private boolean safeKey(String key) {
        return key != null && key.matches("[0-9a-f-]{36}\\.(png|jpg)");
    }
}
