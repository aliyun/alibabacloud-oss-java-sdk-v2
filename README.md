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

Configure `EncryptionConfiguration` on the existing `OSSEncryptionClient`. `ContentEncryptionAlgorithm.AES_CTR` (AES-256-CTR) remains the default and supports range reads and multipart uploads, but does not authenticate content. `ContentEncryptionAlgorithm.AES_GCM` selects AES-256-GCM without a KDF. New GCM objects use `x-oss-meta-client-side-encryption-cek-alg: AES/GCM/NoPadding,gcm-tail-v1` and append one 16-byte authentication tag to the ciphertext. New writes omit the standalone `format` and `tag` metadata fields. The client can still read earlier GCM objects with either a standalone `format` field or a detached tag in `x-oss-meta-client-side-encryption-tag`; earlier clients cannot read the new metadata layout. These are OSS envelope formats, not AWS-compatible formats.

- **Upload:** `putObject` streams a known-length body without buffering the entire plaintext and rejects caller-supplied `Content-MD5`. Use `putObject` for empty objects and multipart upload for objects above the single PUT limit. Set `csePartSize` and `cseDataSize` to the plaintext sizes, pass the returned `CSEContext` to `uploadPart` on the same client instance, and upload consecutive parts starting at 1. Each non-final part must be aligned to 16 bytes. Only the final part includes the tag; pass all successful part numbers and ETags to `completeMultipartUpload`. GCM uploads are not subject to the 64 MiB download limit; ordinary OSS request limits and the GCM size limit still apply.
- **Failure handling:** GCM request bodies are not replayable. If a part upload fails after it starts, abort the upload and start a new one. If completion has an uncertain outcome, check whether the object was created before starting another upload. Automatic multipart uploads and cross-process resume are not supported.
- **Download:** GCM GET requires the full response and `Content-Length`; range reads, partial reads, and server-side processing are not supported. Use a CTR client to read existing CTR objects.

GCM samples require Bouncy Castle (`org.bouncycastle:bcprov-jdk18on`) at runtime. The `samples/pom.xml` already declares it. If you build the Java classpath manually, include its JAR.

The GCM upload samples (`ClientGcmPutObject`, `ClientGcmMultipartUpload`, and their `Async` variants) only upload and require a public key. To download an existing object, run `ClientGcmGetObject` or `ClientGcmGetObjectAsync` with `--region`, `--bucket`, `--key`, `--private_key` (matching RSA PKCS#8 PEM), and `--download_path` (a new local destination). Both download samples support:

| `--download_mode` | SDK configuration | When to use it |
| --- | --- | --- |
| `default` (also when omitted) | None | Authenticate before returning plaintext. The encrypted response must fit in 64 MiB, including the 16-byte `gcm-tail-v1` tag. |
| `larger-buffer` | `setBufferSize(long)` | Authenticate before returning plaintext for a larger response. For a 100 MiB file, use `--download_buffer_size=134217728` (128 MiB, also the sample default for this mode). Downloads are limited by Java array capacity (less than 2 GiB) and available heap. |
| `delayed` | `enableDelayedAuthenticationMode(true)` | Stream a larger object without the full-object buffer. Bytes returned before clean EOF are **not authenticated**; do not use them until the entire stream has been read without error. |

The download samples write to a temporary file in the destination directory and only move it to the destination after successful authentication; they attempt to remove the temporary file on failure. Choose a trusted destination directory because the temporary file in delayed mode may contain unauthenticated plaintext. Delayed authentication is opt-in, requires a streaming GCM provider (Bouncy Castle by default), and is never selected automatically on a buffer overflow.

The `Async` samples use `OSSEncryptionClient.forAsync(OSSAsyncClient, EncryptionConfiguration)` with `ContentEncryptionAlgorithm.AES_GCM`. The async PUT, multipart, and GET methods return `CompletableFuture` and use `OSSAsyncClient` for network I/O. Submit each multipart part only after the preceding part succeeds. Async GCM GET requires a streaming async HTTP transport (the default Apache transport supports it); it does not fall back to synchronous GET or whole-response buffering in the transport. The returned body is still an `InputStream`: close the result, and in delayed mode read through a successful EOF before using the plaintext.

To require key commitment, select `ContentEncryptionAlgorithm.AES_GCM_WITH_KEY_COMMITMENT` in `EncryptionConfiguration.algorithm(...)`. This mode supports synchronous and asynchronous PUT, sequential multipart upload and whole-object GET. It writes `AES-256-GCM-HKDF-SHA512-COMMIT-KEY,gcm-commit-v1` in `x-oss-meta-client-side-encryption-cek-alg` and still reads earlier committing objects with a standalone `format` field. The default `AES_CTR` is unchanged. A client configured for key commitment rejects objects without it; read or re-encrypt existing objects with the algorithm that originally wrote them. The OSS format is not interoperable with the S3 Encryption Client.

In `gcm-commit-v1`, HKDF-SHA-512 uses the random per-object message ID as salt and derives separate commitment and content-encryption values from the data key. The SDK stores the message ID and commitment in object metadata, unwraps only the data key, and rejects a commitment mismatch before reading the body for decryption. This check does not bind the object to a bucket or key name and does not replace GCM tag verification, including in delayed authentication mode.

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