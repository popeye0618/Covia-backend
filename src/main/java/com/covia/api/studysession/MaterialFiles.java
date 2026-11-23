package com.covia.api.studysession;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import java.io.IOException;

@Service
@Slf4j
@RequiredArgsConstructor
public class MaterialFiles {
    private final MaterialRecords records;
    private final MaterialBucket bucket;
    private final ClamScanner scanner;
    private final JdbcClient db;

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
            throw SessionError.FILE_UNAVAILABLE.failure();
        } catch (RuntimeException e) {
            records.abandon(slot.key(), storageAttempted);
            throw e;
        }
    }

    @Scheduled(initialDelay = 30000, fixedDelay = 60000)
    public void cleanObjects() {
        var keys = db.sql("""
                select object_key from session_file_objects where material_id is null and not_before <= utc_timestamp(6)
                order by not_before limit 50
                """)
                .query(String.class).list();
        for (String key : keys) {
            int claimed = db.sql("""
                    update session_file_objects set claimed=true,not_before=utc_timestamp(6) + interval 5 minute
                    where object_key=? and material_id is null and not_before<=utc_timestamp(6)
                    """).param(key).update();
            if (claimed == 0) continue;
            try {
                bucket.delete(key);
                db.sql("delete from session_file_objects where object_key=? and material_id is null and claimed=true").param(key).update();
            } catch (RuntimeException e) {
                log.warn("스터디 자료 객체 삭제를 재시도합니다. key={}", key, e);
            }
        }
    }
}
