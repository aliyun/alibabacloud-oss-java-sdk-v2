package com.example.oss;

import com.aliyun.sdk.service.oss2.encryption.OSSEncryptionClient;
import com.aliyun.sdk.service.oss2.io.BoundedInputStream;
import com.aliyun.sdk.service.oss2.models.*;
import com.aliyun.sdk.service.oss2.transport.BinaryData;
import org.apache.commons.cli.CommandLine;
import org.apache.commons.cli.Option;
import org.apache.commons.cli.Options;
import org.apache.commons.cli.ParseException;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

import static com.example.oss.ClientGcmPutObjectAsync.await;

public class ClientGcmMultipartUploadAsync implements Example {
    private static final long PART_SIZE = 8L * 1024 * 1024;

    private static void execute(
            String endpoint,
            String region,
            String bucket,
            String key,
            String filePath,
            String publicKeyPath) throws Exception {

        Path file = Paths.get(filePath);
        long length = Files.size(file);
        if (length == 0) {
            throw new IllegalArgumentException("Use ClientGcmPutObjectAsync for empty files");
        }
        try (OSSEncryptionClient client = ClientGcmPutObjectAsync.openUploadClient(endpoint, region, publicKeyPath)) {
            upload(client, bucket, key, file, length);
        }
    }

    private static void upload(OSSEncryptionClient client, String bucket, String key, Path file, long length)
            throws Exception {
        InitiateMultipartUploadRequest initiateRequest = InitiateMultipartUploadRequest.newBuilder()
                .bucket(bucket)
                .key(key)
                .csePartSize(PART_SIZE)
                .cseDataSize(length)
                .build();
        InitiateMultipartUploadResult initiated = await(client.initiateMultipartUploadAsync(initiateRequest));
        String uploadId = initiated.initiateMultipartUpload().uploadId();
        System.out.printf("Initiated async multipart upload: uploadId=%s%n", uploadId);

        List<Part> receipts = new ArrayList<>();
        try (InputStream source = Files.newInputStream(file)) {
            long number = 1;
            for (long remaining = length; remaining > 0; number++) {
                long partLength = Math.min(remaining, PART_SIZE);
                InputStream part = source;
                if (remaining > partLength) {
                    BoundedInputStream bounded = new BoundedInputStream(source, partLength);
                    bounded.setPropagateClose(false);
                    part = bounded;
                }
                UploadPartRequest request = UploadPartRequest.newBuilder()
                        .bucket(bucket)
                        .key(key)
                        .uploadId(uploadId)
                        .partNumber(number)
                        .body(BinaryData.fromStream(part, partLength))
                        .build();
                // The next request must wait for this part's successful receipt.
                UploadPartResult result = await(client.uploadPartAsync(initiated.cseContext(), request));
                receipts.add(Part.newBuilder()
                        .partNumber(number)
                        .eTag(result.eTag())
                        .build());
                System.out.printf("Uploaded part %d: ETag=%s%n", number, result.eTag());
                remaining -= partLength;
            }
        } catch (Exception failure) {
            boolean interrupted = Thread.interrupted();
            try {
                AbortMultipartUploadRequest request = AbortMultipartUploadRequest.newBuilder()
                        .bucket(bucket)
                        .key(key)
                        .uploadId(uploadId)
                        .build();
                await(client.abortMultipartUploadAsync(request));
            } catch (Exception abortFailure) {
                failure.addSuppressed(abortFailure);
            } finally {
                if (interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
            throw failure;
        }

        try {
            CompleteMultipartUploadRequest request = CompleteMultipartUploadRequest.newBuilder()
                    .bucket(bucket)
                    .key(key)
                    .uploadId(uploadId)
                    .completeMultipartUpload(CompleteMultipartUpload.newBuilder()
                            .parts(receipts)
                            .build())
                    .build();
            CompleteMultipartUploadResult result = await(client.completeMultipartUploadAsync(request));
            System.out.printf("Completed async multipart upload: requestId=%s%n", result.requestId());
        } catch (Exception failure) {
            System.err.printf("Completion may have succeeded. Check oss://%s/%s and uploadId=%s before retrying.%n",
                    bucket, key, uploadId);
            throw failure;
        }
    }

    @Override
    public Options getOptions() {
        Options opts = new Options();
        opts.addOption(Option.builder().longOpt("endpoint").desc("An optional custom OSS endpoint.").hasArg().get());
        opts.addOption(Option.builder().longOpt("region").desc("The region of the bucket.").hasArg().required().get());
        opts.addOption(Option.builder().longOpt("bucket").desc("The name of an existing bucket.").hasArg().required().get());
        opts.addOption(Option.builder().longOpt("key").desc("The target object name. An existing object may be overwritten.").hasArg().required().get());
        opts.addOption(Option.builder().longOpt("file_path").desc("The local file to upload.").hasArg().required().get());
        opts.addOption(Option.builder().longOpt("public_key").desc("Path to the RSA X.509 public key PEM for key wrapping.").hasArg().required().get());
        return opts;
    }

    @Override
    public void runCmd(CommandLine cmd) throws ParseException {
        String endpoint = cmd.getParsedOptionValue("endpoint");
        String region = cmd.getParsedOptionValue("region");
        String bucket = cmd.getParsedOptionValue("bucket");
        String key = cmd.getParsedOptionValue("key");
        String filePath = cmd.getParsedOptionValue("file_path");
        String publicKeyPath = cmd.getParsedOptionValue("public_key");
        try {
            execute(endpoint, region, bucket, key, filePath, publicKeyPath);
        } catch (Exception failure) {
            ClientGcmPutObject.reportFailure("Async GCM multipart upload", failure);
        }
    }
}