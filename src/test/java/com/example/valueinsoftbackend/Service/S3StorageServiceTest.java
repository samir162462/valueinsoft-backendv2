package com.example.valueinsoftbackend.Service;

import com.example.valueinsoftbackend.Config.S3Properties;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

import java.io.ByteArrayInputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class S3StorageServiceTest {

    @Test
    void streamUploadPreservesKnownLengthAndContentType() {
        S3Client s3Client = mock(S3Client.class);
        S3Properties properties = new S3Properties();
        properties.setBucketName("memory-test");
        S3StorageService service = new S3StorageService(
                s3Client,
                mock(S3Presigner.class),
                properties);

        service.uploadFile(
                "imports/original.csv",
                new ByteArrayInputStream(new byte[]{1, 2, 3}),
                3,
                "text/csv");

        ArgumentCaptor<PutObjectRequest> request = ArgumentCaptor.forClass(PutObjectRequest.class);
        verify(s3Client).putObject(request.capture(), any(RequestBody.class));
        assertEquals("memory-test", request.getValue().bucket());
        assertEquals("imports/original.csv", request.getValue().key());
        assertEquals("text/csv", request.getValue().contentType());
        assertEquals(3L, request.getValue().contentLength());
    }
}
