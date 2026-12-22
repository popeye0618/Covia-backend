package com.covia.api.studysession.service;

import com.covia.api.studysession.error.SessionErrorCode;
import com.covia.api.studysession.repository.MaterialBucket;
import com.covia.api.studysession.repository.MaterialRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;

@Service
@Slf4j
@RequiredArgsConstructor
public class MaterialFileService {
    private final MaterialService records;
    private final MaterialBucket bucket;
    private final ClamScanner scanner;
    private final MaterialRepository materials;

    public record Download(String title, long sizeBytes, InputStream content) {}

    public Download download(long user, long study, long session, long id) {
        var entry = records.download(user, study, session, id);
        return new Download(entry.title(), entry.sizeBytes(), bucket.get(entry.objectKey()));
    }

    public void upload(long user, long study, long session, Long task, Long replacing, Long version, MultipartFile file) {
        var slot = records.reserve(user, study, session, task, replacing, version);
        boolean storageAttempted = false;
        try {
            var format = MaterialFormat.inspect(file);
            scanner.scan(file);
            try (var stream = file.getInputStream()) {
                storageAttempted = true;
                bucket.put(slot.key(), stream, file.getSize(), format.mime());
            }
            records.publish(slot, format.name(), format.mime(), file.getSize());
        } catch (IOException e) {
            records.abandon(slot.key(), storageAttempted);
            throw SessionErrorCode.FILE_UNAVAILABLE.failure();
        } catch (RuntimeException e) {
            records.abandon(slot.key(), storageAttempted);
            throw e;
        }
    }

    @Scheduled(initialDelay = 30000, fixedDelay = 60000)
    public void cleanObjects() {
        var keys = materials.pendingObjectKeys();
        for (String key : keys) {
            boolean claimed = materials.claimObject(key);
            if (!claimed) {
                continue;
            }
            try {
                bucket.delete(key);
                materials.removeClaimedObject(key);
            } catch (RuntimeException e) {
                log.warn("스터디 자료 객체 삭제를 재시도합니다. key={}", key, e);
            }
        }
    }
}
