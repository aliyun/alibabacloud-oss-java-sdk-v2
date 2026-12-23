package com.example.oss;

import com.aliyun.sdk.service.oss2.OSSAsyncClient;
import com.aliyun.sdk.service.oss2.OSSAsyncClientBuilder;
import com.aliyun.sdk.service.oss2.credentials.EnvironmentVariableCredentialsProvider;
import com.aliyun.sdk.service.oss2.encryption.ContentEncryptionAlgorithm;
import com.aliyun.sdk.service.oss2.encryption.EncryptionConfiguration;
import com.aliyun.sdk.service.oss2.encryption.OSSEncryptionClient;
import com.aliyun.sdk.service.oss2.encryption.OaepRsaMasterCipher;
import com.aliyun.sdk.service.oss2.models.PutObjectRequest;
import com.aliyun.sdk.service.oss2.models.PutObjectResult;
import com.aliyun.sdk.service.oss2.transport.BinaryData;
import org.apache.commons.cli.CommandLine;
import org.apache.commons.cli.Option;
import org.apache.commons.cli.Options;
import org.apache.commons.cli.ParseException;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;

public class ClientGcmPutObjectAsync implements Example {

    private static void execute(
            String endpoint,
            String region,
            String bucket,
            String key,
            String filePath,
            String publicKeyPath) throws Exception {

        Path file = Paths.get(filePath);
        long length = Files.size(file);
        try (OSSEncryptionClient client = openUploadClient(endpoint, region, publicKeyPath);
             InputStream input = Files.newInputStream(file)) {
            PutObjectRequest request = PutObjectRequest.newBuilder()
                    .bucket(bucket)
                    .key(key)
                    .body(BinaryData.fromStream(input, length))
                    .build();
            PutObjectResult result = await(client.putObjectAsync(request));
            System.out.printf("status code:%d, request id:%s, eTag:%s%n",
                    result.statusCode(), result.requestId(), result.eTag());
        }
    }

    static OSSEncryptionClient openUploadClient(String endpoint, String region, String publicKeyPath) throws IOException {
        EncryptionConfiguration encryption = EncryptionConfiguration.newBuilder()
                .algorithm(ContentEncryptionAlgorithm.AES_GCM)
                .masterCipher(OaepRsaMasterCipher.ofSha256(ClientGcmPutObject.readPem(publicKeyPath), null, null))
                .build();
        return openClient(endpoint, region, encryption);
    }

    static OSSEncryptionClient openClient(String endpoint, String region, EncryptionConfiguration encryption) {
        OSSAsyncClientBuilder builder = OSSAsyncClient.newBuilder().region(region)
                .credentialsProvider(new EnvironmentVariableCredentialsProvider());
        if (endpoint != null) {
            builder.endpoint(endpoint);
        }
        OSSAsyncClient client = builder.build();
        try {
            return OSSEncryptionClient.forAsync(client, encryption);
        } catch (RuntimeException | Error failure) {
            try {
                client.close();
            } catch (Exception closeFailure) {
                failure.addSuppressed(closeFailure);
            }
            throw failure;
        }
    }

    static <T> T await(CompletableFuture<T> future) throws Exception {
        try {
            return future.get();
        } catch (InterruptedException e) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            throw e;
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof Exception) {
                throw (Exception) cause;
            }
            if (cause instanceof Error) {
                throw (Error) cause;
            }
            throw e;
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
            ClientGcmPutObject.reportFailure("Async GCM PUT", failure);
        }
    }
}