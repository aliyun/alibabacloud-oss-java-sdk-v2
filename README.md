# Alibaba Cloud OSS SDK for Java V2

[![GitHub version](https://badge.fury.io/gh/aliyun%2Falibabacloud-oss-java-sdk-v2.svg)](https://badge.fury.io/gh/aliyun%2Falibabacloud-oss-java-sdk-v2)

alibabacloud-oss-java-sdk-v2 is the v2 of the OSS SDK for the Java programming language

## [README in Chinese](README-CN.md)

## About
> - This Java SDK is based on the official APIs of [Alibaba Cloud OSS](http://www.aliyun.com/product/oss/).
> - Alibaba Cloud Object Storage Service (OSS) is a cloud storage service provided by Alibaba Cloud, featuring massive capacity, security, a low cost, and high reliability. 
> - The OSS can store any type of files and therefore applies to various websites, development enterprises and developers.
> - With this SDK, you can upload, download and manage data on any app anytime and anywhere conveniently. 

## Running Environment
> - Java 8 or above. 

## Installing
### Install the version through maven
The recommended way to use the Alibaba Cloud OSS SDK for Java in your project is to consume it from Maven. Import as follows:
```
<dependency>
    <groupId>com.aliyun</groupId>
    <artifactId>alibabacloud-oss-v2</artifactId>
    <version>latest version</version>
</dependency>
```

### Install from the source code
Once you check out the code from GitHub, you can build it using Maven. Use the following command to build:
```
mvn clean install -DskipTests
```

## Getting Started
#### List Bucket
```java
package com.example.oss;

import com.aliyun.sdk.service.oss2.OSSClient;
import com.aliyun.sdk.service.oss2.OSSClientBuilder;
import com.aliyun.sdk.service.oss2.credentials.CredentialsProvider;
import com.aliyun.sdk.service.oss2.credentials.EnvironmentVariableCredentialsProvider;
import com.aliyun.sdk.service.oss2.models.*;
import com.aliyun.sdk.service.oss2.paginator.ListBucketsIterable;

public class Example {
    public static void main(String[] args) {
        String region = "cn-hangzhou";

        CredentialsProvider provider = new EnvironmentVariableCredentialsProvider();
        OSSClientBuilder clientBuilder = OSSClient.newBuilder()
                .credentialsProvider(provider)
                .region(region);

        try (OSSClient client = clientBuilder.build()) {

            ListBucketsIterable paginator = client.listBucketsPaginator(
                    ListBucketsRequest.newBuilder()
                            .build());

            for (ListBucketsResult result : paginator) {
                for (BucketSummary info : result.buckets()) {
                    System.out.printf("bucket: name:%s, region:%s, storageClass:%s\n", info.name(), info.region(), info.storageClass());
                }
            }

        } catch (Exception e) {
            //If the exception is caused by ServiceException, detailed information can be obtained in this way.
            // ServiceException se = ServiceException.asCause(e);
            // if (se != null) {
            //    System.out.printf("ServiceException: requestId:%s, errorCode:%s\n", se.requestId(), se.errorCode());
            //}
            System.out.printf("error:\n%s", e);
        }
    }
}
```

#### List Objects
```java
package com.example.oss;

import com.aliyun.sdk.service.oss2.OSSClient;
import com.aliyun.sdk.service.oss2.OSSClientBuilder;
import com.aliyun.sdk.service.oss2.credentials.CredentialsProvider;
import com.aliyun.sdk.service.oss2.credentials.EnvironmentVariableCredentialsProvider;
import com.aliyun.sdk.service.oss2.models.*;
import com.aliyun.sdk.service.oss2.paginator.ListObjectsV2Iterable;

public class Example {
    public static void main(String[] args) {
        String region = "cn-hangzhou";
        String bucket = "your bucket name";

        CredentialsProvider provider = new EnvironmentVariableCredentialsProvider();
        OSSClientBuilder clientBuilder = OSSClient.newBuilder()
                .credentialsProvider(provider)
                .region(region);

        try (OSSClient client = clientBuilder.build()) {

            ListObjectsV2Iterable paginator = client.listObjectsV2Paginator(
                    ListObjectsV2Request.newBuilder()
                            .bucket(bucket)
                            .build());

            for (ListObjectsV2Result result : paginator) {
                for (ObjectSummary info : result.contents()) {
                    System.out.printf("bucket: name:%s, region:%s, storageClass:%s\n", info.key(), info.size(), info.lastModified());
                }
            }

        } catch (Exception e) {
            //If the exception is caused by ServiceException, detailed information can be obtained in this way.
            // ServiceException se = ServiceException.asCause(e);
            // if (se != null) {
            //    System.out.printf("ServiceException: requestId:%s, errorCode:%s\n", se.requestId(), se.errorCode());
            //}
            System.out.printf("error:\n%s", e);
        }
    }
}

```

#### Put Object
```java
package com.example.oss;

import com.aliyun.sdk.service.oss2.OSSClient;
import com.aliyun.sdk.service.oss2.OSSClientBuilder;
import com.aliyun.sdk.service.oss2.credentials.CredentialsProvider;
import com.aliyun.sdk.service.oss2.credentials.EnvironmentVariableCredentialsProvider;
import com.aliyun.sdk.service.oss2.models.*;

public class Example {
    public static void main(String[] args) {
        String region = "cn-hangzhou";
        String bucket = "your bucket name";
        String key = "your object name";

        CredentialsProvider provider = new EnvironmentVariableCredentialsProvider();
        OSSClientBuilder clientBuilder = OSSClient.newBuilder()
                .credentialsProvider(provider)
                .region(region);

        try (OSSClient client = clientBuilder.build()) {

            String data = "hello world";

            PutObjectResult result = client.putObject(PutObjectRequest.newBuilder()
                            .bucket(bucket)
                            .key(key)
                            .body(BinaryData.fromString(data))
                    .build());

            System.out.printf("status code:%d, request id:%s, eTag:%s\n",
                    result.statusCode(), result.requestId(), result.eTag());

        } catch (Exception e) {
            //If the exception is caused by ServiceException, detailed information can be obtained in this way.
            // ServiceException se = ServiceException.asCause(e);
            // if (se != null) {
            //    System.out.printf("ServiceException: requestId:%s, errorCode:%s\n", se.requestId(), se.errorCode());
            //}
            System.out.printf("error:\n%s", e);
        }
    }
}

```

## Client-side envelope encryption

Configure `EncryptionConfiguration` on the existing `OSSEncryptionClient`. `ContentEncryptionAlgorithm.AES_CTR` (AES-256-CTR) remains the default and supports range reads and multipart uploads, but does not authenticate content. `ContentEncryptionAlgorithm.AES_GCM` selects AES-256-GCM without a KDF. New GCM objects use `x-oss-meta-client-side-encryption-cek-alg: AES/GCM/NoPadding,gcm-tail-v1` and append one 16-byte authentication tag to the ciphertext. New writes omit the standalone `format` and `tag` metadata fields. Unreleased draft envelopes with a standalone `format` field or detached tag are not supported. SDK versions without GCM support cannot read these objects. These are OSS envelope formats, not AWS-compatible formats.

- **Upload:** `putObject` streams a known-length body without buffering the entire plaintext and rejects caller-supplied `Content-MD5`. Use `putObject` for empty objects and multipart upload for objects above the single PUT limit. Set `csePartSize` and `cseDataSize` to the plaintext sizes, pass the returned `CSEContext` to `uploadPart` on the same client instance, and upload consecutive parts starting at 1. Each non-final part must be aligned to 16 bytes. Only the final part includes the tag; pass all successful part numbers and ETags to `completeMultipartUpload`. GCM uploads are not subject to the 64 MiB download limit; ordinary OSS request limits and the GCM size limit still apply.
- **Failure handling:** GCM request bodies are not replayable. If a part upload fails after it starts, abort the upload and start a new one. If completion has an uncertain outcome, check whether the object was created before starting another upload. Automatic multipart uploads and cross-process resume are not supported.
- **Download:** Authenticated GCM GET requires the full response and `Content-Length`. Server-side processing and `partNumber` are not supported. Use a CTR client to read existing CTR objects.
- **Opt-in synchronous Range GET:** For either GCM format, set `enableUnauthenticatedGcmRangeReads(true)` and use `GetObjectRequest.range("bytes=10-20")` or `range("bytes=10-")`. Suffix and multi-range requests are not supported. Offsets are in plaintext; `body()`, `Content-Length`, and `Content-Range` exclude the 16-byte tail tag. An end beyond EOF is clipped; a start at or beyond EOF is rejected. **The returned content is not authenticated and has no `verify()` method.** Key commitment is still checked for committing objects. This option cannot be combined with post-download authentication, does not affect full-object authentication, and does not enable async range reads.

GCM samples require Bouncy Castle (`org.bouncycastle:bcprov-jdk18on`) at runtime. The `samples/pom.xml` already declares it. If you build the Java classpath manually, include its JAR.

The GCM upload samples (`ClientGcmPutObject`, `ClientGcmMultipartUpload`, and their `Async` variants) only upload and require a public key. To download an existing object, run `ClientGcmGetObject` or `ClientGcmGetObjectAsync` with `--region`, `--bucket`, `--key`, `--private_key` (matching RSA PKCS#8 PEM), and `--download_path` (a new local destination). Both download samples support:

| `--download_mode` | SDK configuration | When to use it |
| --- | --- | --- |
| `default` (also when omitted) | None | Authenticate before returning plaintext. The encrypted response must fit in 64 MiB, including the 16-byte `gcm-tail-v1` tag. |
| `larger-buffer` | `setBufferSize(long)` | Authenticate before returning plaintext for a larger response. For a 100 MiB file, use `--download_buffer_size=134217728` (128 MiB, also the sample default for this mode). Downloads are limited by Java array capacity (less than 2 GiB) and available heap. |
| `delayed` | Sync: `enablePostDownloadAuthentication(true)`; async: `getObjectToSinkAsync(...)` | Read or transfer the full plaintext, then explicitly call `verify()`. EOF, close, and successful completion of the transfer Future do **not** authenticate the plaintext. |

Both download samples stage plaintext in the destination directory and atomically publish it only after authentication, without replacing an existing target. This requires filesystem hard-link support. Use a trusted destination directory. If you want to allow atomic replacement of an existing target in your own synchronous code, use `GcmDownloads.ensureWrite(...)`. The 64 MiB threshold applies only to buffered downloads, not uploads or explicit post-download authentication. Post-download authentication is still subject to GCM, provider, and resource limits; buffered downloads never fall back to it automatically.

The `Async` samples use `OSSEncryptionClient.forAsync(OSSAsyncClient, EncryptionConfiguration)`. Submit each multipart part only after the preceding part succeeds. Use the default Apache transport for async GCM downloads. The SDK rejects transports without internal response consumer supplier support before sending the request. `getObjectAsync()` completes only after authentication and returns an in-memory body. `getObjectToSinkAsync(...)` stages ciphertext on disk, then transfers plaintext to a `WritableByteChannel` on a worker thread. Its result has no download stream: call `verify()` on the result and close it after use. Cancellation and early Future completion (including `orTimeout()` on Java 9+) stop reception and further plaintext transfer. The SDK closes SDK-owned sinks without waiting for their close to finish, including sinks returned after termination. Callers must unblock any pending writes to sinks they own; the SDK does not close or interrupt those sinks. Failed verification does not roll back an arbitrary user sink.

To require key commitment, select `ContentEncryptionAlgorithm.AES_GCM_WITH_KEY_COMMITMENT` in `EncryptionConfiguration.algorithm(...)`. This mode supports synchronous and asynchronous PUT, sequential multipart upload and whole-object GET. It writes `AES-256-GCM-HKDF-SHA512-COMMIT-KEY,gcm-commit-v2` in `x-oss-meta-client-side-encryption-cek-alg` and stores `Base64(messageId),Base64(commitment)` in `x-oss-meta-client-side-encryption-start`. The unpublished `gcm-commit-v1` envelope is not supported. Ensure all readers support the selected GCM format before enabling GCM uploads. The default `AES_CTR` is unchanged. A client configured for key commitment rejects objects without it; read or re-encrypt existing objects with the algorithm that originally wrote them. The OSS format is not interoperable with the S3 Encryption Client.

The commitment mode uses HKDF-SHA-512 to derive both the commitment value and the content encryption key. The SDK unwraps the data key and verifies that it matches the stored commitment before releasing plaintext. This does not bind the object to a bucket or key name and does not replace GCM tag verification. A provider can impose a per-message limit (for example, about 2 GiB in Java 8 SunJCE); smaller multipart parts do not bypass it.

`RsaMasterCipher` retains PKCS#1 v1.5 key wrapping. `OaepRsaMasterCipher.ofSha256` selects OAEP with SHA-256 and MGF1-SHA-256. Use `ofSha256WithRemoteDecryptor` to wrap with a local RSA public key and delegate unwrapping of the data key (and, for `AES_GCM` without commitment, the nonce) to [KMS AsymmetricDecrypt](https://help.aliyun.com/zh/kms/key-management-service/developer-reference/api-kms-2016-01-20-asymmetricdecrypt) with `RSAES_OAEP_SHA_256`, without exporting the private key. Algorithm support does not establish FIPS certification; verify the deployed cryptographic module and its approved operating mode separately.

##  Complete Example
More example projects can be found in the `samples` folder 

### Running Example
> - Go to the sample code folder `samples`.
> - Compile the code `mvn clean package`.
> - Configure credentials values from the environment variables, like `export OSS_ACCESS_KEY_ID="your access key id"`, `export OSS_ACCESS_KEY_SECRET="your access key secrect"`.
> - Take ListBuckets as an example，run `java -jar target/oss-example-1.0.jar ListBuckets --region cn-hangzhou`.

## License
> - Apache-2.0, see [license file](LICENSE)