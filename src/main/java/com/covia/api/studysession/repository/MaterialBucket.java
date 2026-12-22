package com.covia.api.studysession.repository;

import com.covia.api.studysession.error.SessionErrorCode;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;

import java.io.InputStream;
import java.net.URI;
import java.time.Duration;

@Component
public class MaterialBucket {
    private final S3Client client;
    private final String bucket;

    public MaterialBucket(@Value("${app.study-session.s3-bucket}") String bucket,
                          @Value("${app.study-session.s3-region}") String region,
                          @Value("${app.study-session.s3-endpoint}") String endpoint) {
        this.bucket = bucket;
        var builder = S3Client.builder().region(Region.of(region))
                .overrideConfiguration(c -> c.apiCallTimeout(Duration.ofMinutes(2)));
        if (!endpoint.isBlank()) {
            builder.endpointOverride(URI.create(endpoint)).forcePathStyle(true);
        }
        client = builder.build();
    }

    public void put(String key, InputStream data, long size, String mime) {
        configured();
        try {
            client.putObject(b -> b.bucket(bucket).key(key).contentType(mime), RequestBody.fromInputStream(data, size));
        } catch (SdkException e) { throw SessionErrorCode.FILE_UNAVAILABLE.failure(); }
    }

    public InputStream get(String key) {
        configured();
        try { return client.getObject(b -> b.bucket(bucket).key(key)); }
        catch (SdkException e) { throw SessionErrorCode.FILE_UNAVAILABLE.failure(); }
    }

    public void delete(String key) {
        configured();
        try { client.deleteObject(b -> b.bucket(bucket).key(key)); }
        catch (SdkException e) { throw SessionErrorCode.FILE_UNAVAILABLE.failure(); }
    }

    private void configured() {
        if (bucket.isBlank()) {
            throw SessionErrorCode.FILE_UNAVAILABLE.failure();
        }
    }

    @PreDestroy
    public void close() { client.close(); }
}
