package com.aliyun.autowonder.storage;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/daemon/local-objects")
@Profile("local-storage-dev")
@ConditionalOnProperty(prefix = "local-object-storage", name = "enabled", havingValue = "true")
public class LocalHttpObjectStorageController {
    private final LocalHttpObjectStorage storage;

    public LocalHttpObjectStorageController(ObjectStorage storage) {
        this.storage = (LocalHttpObjectStorage) storage;
    }

    @GetMapping("/{token:[A-Za-z0-9_-]{43}}")
    public ResponseEntity<byte[]> download(@PathVariable String token) {
        byte[] data = storage.download(token);
        return data == null
                ? ResponseEntity.notFound().build()
                : ResponseEntity.ok()
                        .cacheControl(CacheControl.noStore())
                        .contentType(MediaType.APPLICATION_OCTET_STREAM)
                        .body(data);
    }

    @PutMapping("/{token:[A-Za-z0-9_-]{43}}")
    public ResponseEntity<Void> upload(@PathVariable String token, @RequestBody byte[] data) {
        return storage.upload(token, data)
                ? ResponseEntity.noContent().build()
                : ResponseEntity.notFound().build();
    }
}
