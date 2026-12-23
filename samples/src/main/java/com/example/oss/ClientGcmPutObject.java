package com.example.oss;

import com.aliyun.sdk.service.oss2.OSSClient;
import com.aliyun.sdk.service.oss2.OSSClientBuilder;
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
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

public class ClientGcmPutObject implements Example {

    static void execute(
            String endpoint,
            String region,
            String bucket,
            String key,
            String filePath,
            String publicKeyPath) throws Exception {

        Path file = Paths.get(filePath);
        long length = Files.size(file);
        // Only the public key is needed for upload; no download is performed here.
        try (OSSEncryptionClient client = openUploadClient(endpoint, region, publicKeyPath);
             InputStream input = Files.newInputStream(file)) {
            PutObjectRequest request = PutObjectRequest.newBuilder()
                    .bucket(bucket)
                    .key(key)
                    .body(BinaryData.fromStream(input, length))
                    .build();

            PutObjectResult result = client.putObject(request);
            System.out.printf("status code:%d, request id:%s, eTag:%s%n",
                    result.statusCode(), result.requestId(), result.eTag());
        }
    }

    static void reportFailure(String operation, Throwable failure) {
        System.err.printf("%s failed: %s%n", operation, failure);
        for (Throwable suppressed : failure.getSuppressed()) {
            System.err.printf("Cleanup failed: %s%n", suppressed);
        }
    }

    static OSSEncryptionClient openUploadClient(String endpoint, String region, String publicKeyPath) throws IOException {
        EncryptionConfiguration encryption = EncryptionConfiguration.newBuilder()
                .algorithm(ContentEncryptionAlgorithm.AES_GCM)
                .masterCipher(OaepRsaMasterCipher.ofSha256(readPem(publicKeyPath), null, null))
                .build();
        return openClient(endpoint, region, encryption);
    }

    static OSSEncryptionClient openClient(String endpoint, String region, EncryptionConfiguration encryption) {
        OSSClientBuilder builder = OSSClient.newBuilder().region(region)
                .credentialsProvider(new EnvironmentVariableCredentialsProvider());
        if (endpoint != null) {
            builder.endpoint(endpoint);
        }
        return new OSSEncryptionClient(builder.build(), encryption);
    }

    static String readPem(String path) throws IOException {
        return new String(Files.readAllBytes(Paths.get(path)), StandardCharsets.US_ASCII);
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
        } catch (Exception e) {
            reportFailure("GCM PUT", e);
        }
    }
}