package com.example.oss;

import com.aliyun.sdk.service.oss2.encryption.ContentEncryptionAlgorithm;
import com.aliyun.sdk.service.oss2.encryption.EncryptionConfiguration;
import com.aliyun.sdk.service.oss2.encryption.GcmDownloadResult;
import com.aliyun.sdk.service.oss2.transport.BinaryDataConsumerSupplier;
import com.aliyun.sdk.service.oss2.encryption.OSSEncryptionClient;
import com.aliyun.sdk.service.oss2.encryption.OaepRsaMasterCipher;
import com.aliyun.sdk.service.oss2.models.GetObjectRequest;
import com.aliyun.sdk.service.oss2.models.GetObjectResult;
import com.aliyun.sdk.service.oss2.utils.IOUtils;
import org.apache.commons.cli.CommandLine;
import org.apache.commons.cli.Option;
import org.apache.commons.cli.Options;
import org.apache.commons.cli.ParseException;

import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;

public class ClientGcmGetObjectAsync implements Example {

    private static void execute(
            String endpoint,
            String region,
            String bucket,
            String key,
            String privateKeyPath,
            String downloadPath,
            String mode,
            String bufferSize) throws Exception {

        Path target = Paths.get(downloadPath).toAbsolutePath();
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            throw new IllegalArgumentException("Download target already exists: " + target);
        }
        EncryptionConfiguration.Builder encryption = EncryptionConfiguration.newBuilder()
                .algorithm(ContentEncryptionAlgorithm.AES_GCM)
                .masterCipher(OaepRsaMasterCipher.ofSha256(null, ClientGcmPutObject.readPem(privateKeyPath), null));
        if (bufferSize != null && !"larger-buffer".equals(mode)) {
            throw new IllegalArgumentException("--download_buffer_size requires --download_mode=larger-buffer");
        }
        switch (mode) {
            case "default":
                // Authenticate before exposing plaintext. The default limit includes the tail tag.
                break;
            case "larger-buffer":
                encryption.setBufferSize(bufferSize == null ? 128L * 1024 * 1024 : Long.parseLong(bufferSize));
                break;
            case "delayed":
                break;
            default:
                throw new IllegalArgumentException("--download_mode must be default, larger-buffer, or delayed");
        }
        GetObjectRequest request = GetObjectRequest.newBuilder()
                .bucket(bucket)
                .key(key)
                .build();

        Path temporary = Files.createTempFile(target.getParent(), ".oss-gcm-", ".part");
        try {
            try (OSSEncryptionClient client = ClientGcmPutObjectAsync.openClient(endpoint, region, encryption.build());
                 OutputStream output = Files.newOutputStream(temporary)) {
                if ("delayed".equals(mode)) {
                    BinaryDataConsumerSupplier sink = new BinaryDataConsumerSupplier() {
                        @Override
                        public Object get() {
                            return java.nio.channels.Channels.newChannel(output);
                        }

                        @Override
                        public boolean isReplayable() {
                            return false;
                        }

                        @Override
                        public boolean autoRelease() {
                            return false;
                        }
                    };
                    try (GcmDownloadResult result = ClientGcmPutObjectAsync.await(client.getObjectToSinkAsync(request, sink))) {
                        result.verify();
                    }
                } else {
                    try (GetObjectResult result = ClientGcmPutObjectAsync.await(client.getObjectAsync(request))) {
                        IOUtils.copy(result.body(), output, 8192);
                    }
                }
            }
            ClientGcmGetObject.publishVerifiedDownload(temporary, target);
        } catch (Exception | Error failure) {
            try {
                Files.deleteIfExists(temporary);
            } catch (Exception cleanupFailure) {
                failure.addSuppressed(cleanupFailure);
            }
            throw failure;
        }
        System.out.printf("Authenticated async download succeeded: mode=%s, file=%s%n", mode, target);
    }

    @Override
    public Options getOptions() {
        Options opts = new Options();
        opts.addOption(Option.builder().longOpt("endpoint").desc("An optional custom OSS endpoint.").hasArg().get());
        opts.addOption(Option.builder().longOpt("region").desc("The region of the bucket.").hasArg().required().get());
        opts.addOption(Option.builder().longOpt("bucket").desc("The name of the existing bucket.").hasArg().required().get());
        opts.addOption(Option.builder().longOpt("key").desc("The key of an existing AES-GCM encrypted object.").hasArg().required().get());
        opts.addOption(Option.builder().longOpt("private_key").desc("Path to the local RSA PKCS#8 private key PEM.").hasArg().required().get());
        opts.addOption(Option.builder().longOpt("download_path").desc("Local destination; must not already exist.").hasArg().required().get());
        opts.addOption(Option.builder().longOpt("download_mode").desc("default (64 MiB), larger-buffer, or delayed.").hasArg().get());
        opts.addOption(Option.builder().longOpt("download_buffer_size").desc("Encrypted response limit in bytes for larger-buffer; defaults to 128 MiB.").hasArg().get());
        return opts;
    }

    @Override
    public void runCmd(CommandLine cmd) throws ParseException {
        String endpoint = cmd.getParsedOptionValue("endpoint");
        String region = cmd.getParsedOptionValue("region");
        String bucket = cmd.getParsedOptionValue("bucket");
        String key = cmd.getParsedOptionValue("key");
        String privateKeyPath = cmd.getParsedOptionValue("private_key");
        String downloadPath = cmd.getParsedOptionValue("download_path");
        String mode = cmd.getOptionValue("download_mode", "default");
        String bufferSize = cmd.getParsedOptionValue("download_buffer_size");
        try {
            execute(endpoint, region, bucket, key, privateKeyPath, downloadPath, mode, bufferSize);
        } catch (Exception failure) {
            ClientGcmPutObject.reportFailure("Async GCM GET", failure);
            if (failure.getCause() != null) {
                System.err.printf("Cause: %s%n", failure.getCause());
            }
        }
    }
}
