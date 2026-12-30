package com.example.oss;

import com.aliyun.sdk.service.oss2.encryption.ContentEncryptionAlgorithm;
import com.aliyun.sdk.service.oss2.encryption.EncryptionConfiguration;
import com.aliyun.sdk.service.oss2.encryption.OSSEncryptionClient;
import com.aliyun.sdk.service.oss2.encryption.OaepRsaMasterCipher;
import com.aliyun.sdk.service.oss2.encryption.VerifiableInputStream;
import com.aliyun.sdk.service.oss2.models.GetObjectRequest;
import com.aliyun.sdk.service.oss2.models.GetObjectResult;
import com.aliyun.sdk.service.oss2.utils.IOUtils;
import org.apache.commons.cli.CommandLine;
import org.apache.commons.cli.Option;
import org.apache.commons.cli.Options;
import org.apache.commons.cli.ParseException;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;

public class ClientGcmGetObject implements Example {

    static void execute(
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
                // Authenticate first. The encrypted response, including its tail tag, must fit in 64 MiB.
                break;
            case "larger-buffer":
                // Authenticate first, with a higher heap cost. The buffer must fit the encrypted response.
                encryption.setBufferSize(bufferSize == null ? 128L * 1024 * 1024 : Long.parseLong(bufferSize));
                break;
            case "delayed":
                encryption.enablePostDownloadAuthentication(true);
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
            try (OSSEncryptionClient client = ClientGcmPutObject.openClient(endpoint, region, encryption.build());
                 GetObjectResult result = client.getObject(request);
                 OutputStream output = Files.newOutputStream(temporary)) {
                IOUtils.copy(result.body(), output, 8192);
                if ("delayed".equals(mode)) {
                    ((VerifiableInputStream) result.body()).verify();
                }
            }
            publishVerifiedDownload(temporary, target);
        } catch (Exception | Error failure) {
            try {
                Files.deleteIfExists(temporary);
            } catch (Exception cleanupFailure) {
                failure.addSuppressed(cleanupFailure);
            }
            throw failure;
        }
        System.out.printf("Authenticated download succeeded: mode=%s, file=%s%n", mode, target);
    }

    static void publishVerifiedDownload(Path temporary, Path target) throws IOException {
        // A hard link publishes the complete file without replacing an existing target.
        try {
            Files.createLink(target, temporary);
        } catch (UnsupportedOperationException unsupported) {
            throw new IOException("Atomic publication without replacement requires hard-link support", unsupported);
        }
        try {
            Files.delete(temporary);
        } catch (IOException | SecurityException cleanupFailure) {
            System.err.printf("Download published, but could not remove staging file %s: %s%n", temporary, cleanupFailure);
        }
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
        } catch (Exception e) {
            ClientGcmPutObject.reportFailure("GCM GET", e);
        }
    }
}
