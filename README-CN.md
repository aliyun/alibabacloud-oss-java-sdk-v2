
# Alibaba Cloud OSS SDK for Java V2

[![GitHub version](https://badge.fury.io/gh/aliyun%2Falibabacloud-oss-java-sdk-v2.svg)](https://badge.fury.io/gh/aliyun%2Falibabacloud-oss-java-sdk-v2)

alibabacloud-oss-java-sdk-v2 是OSS在Java编译语言下的第二版SDK

## [README in English](README-CN.md)

## 关于
> - 此Java SDK基于[阿里云对象存储服务](http://www.aliyun.com/product/oss/)官方API构建。
> - 阿里云对象存储（Object Storage Service，简称OSS），是阿里云对外提供的海量，安全，低成本，高可靠的云存储服务。
> - OSS适合存放任意文件类型，适合各种网站、开发企业及开发者使用。
> - 使用此SDK，用户可以方便地在任何应用、任何时间、任何地点上传，下载和管理数据。

## 运行环境
> - Java 8 及以上。

## 安装方法
### 通过 Maven 安装
在您的项目中使用阿里云OSS Java SDK的推荐方法是通过Maven安装，导入如下：
```
<dependency>
    <groupId>com.aliyun</groupId>
    <artifactId>alibabacloud-oss-v2</artifactId>
    <version>latest version</version>
</dependency>
```

### 通过源码安装
当您从GitHub下载代码后，可以使用Maven命令进行构建，并安装：

```
mvn clean install -DskipTests
```

## 快速使用
#### 获取存储空间列表（List Bucket）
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

#### 获取文件列表（List Objects）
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

#### 上传文件（Put Object）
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

## 客户端信封加密

通过 `EncryptionConfiguration` 配置现有的 `OSSEncryptionClient`。内容加密算法与数据密钥包裹算法分别配置：

| 内容算法 | 配置 | 支持的操作 |
| --- | --- | --- |
| AES-256-CTR | `ContentEncryptionAlgorithm.AES_CTR`（默认） | 上传、下载、范围读取、分片上传；不提供内容认证。 |
| AES-256-GCM（无 KDF） | `ContentEncryptionAlgorithm.AES_GCM` | 已知长度的流式上传、顺序分片上传、完整对象认证下载。下载默认加密响应体上限为 64 MiB，可配置。 |

```java
MasterCipher masterCipher = OaepRsaMasterCipher.ofSha256(keyPair, null);
EncryptionConfiguration config = EncryptionConfiguration.newBuilder()
        .masterCipher(masterCipher)
        .algorithm(ContentEncryptionAlgorithm.AES_GCM)
        .build();
OSSEncryptionClient encryptionClient = new OSSEncryptionClient(ossClient, config);
```

GCM 为每个对象生成独立的数据密钥和 96 位随机 nonce。新对象写入 `x-oss-meta-client-side-encryption-cek-alg: AES/GCM/NoPadding,gcm-tail-v1`，正文末尾追加一个 16 字节认证标签，不再写独立的 `format` 或 `tag` 元数据。新版仍可读取使用独立 `format` 字段的历史对象，以及标签存于 `x-oss-meta-client-side-encryption-tag` 的更早对象；旧版客户端不能读取新元数据布局。该信封与 AWS 不互通。

- **上传：**`putObject` 流式处理已知长度的正文，不整对象缓冲，不接受调用方提供的 `Content-MD5`。空对象使用 `putObject`；超过单次 PUT 长度限制时，请使用分片上传。分片初始化时填写明文的 `csePartSize` 和 `cseDataSize`，在同一个客户端实例中将返回的 `CSEContext` 传给 `uploadPart`，从第 1 片开始顺序上传。非末片须按 16 字节对齐，只有末片附加标签；完成时提交每片成功回执中的片号和 ETag。上传不受 64 MiB 下载限制，仍须遵守 OSS 接口和 GCM 长度限制。
- **失败处理：**GCM 请求体不可重放。分片开始后失败须中止并重新发起；完成结果不确定时，先查询服务端对象状态。暂不提供自动分片或跨进程续传。
- **下载：**GCM GET 要求返回完整对象和 `Content-Length`，不支持 Range、部分对象读取或服务端内容处理。读取 CTR 对象请使用 CTR 配置。

GCM 示例运行时需要 Bouncy Castle（`org.bouncycastle:bcprov-jdk18on`），`samples/pom.xml` 已声明该依赖。如果手工配置 Java 类路径，请将对应的 JAR 加入类路径。

`ClientGcmPutObject`、`ClientGcmMultipartUpload` 及对应的 `Async` 示例只上传，只需要公钥。下载已存在的对象请单独运行 `ClientGcmGetObject` 或 `ClientGcmGetObjectAsync`，传入 `--region`、`--bucket`、`--key`、`--private_key`（匹配的 RSA PKCS#8 PEM）和 `--download_path`（尚不存在的本地目标文件）。两种下载示例均可选以下模式：

| `--download_mode` | SDK 配置 | 适用场景 |
| --- | --- | --- |
| `default`（可省略） | 无需设置 | 先认证再返回明文。加密响应体须不超过 64 MiB，`gcm-tail-v1` 的 16 字节尾标签计入上限。 |
| `larger-buffer` | `setBufferSize(long)` | 对更大的对象仍先认证再返回明文。下载 100 MiB 原文件时可传 `--download_buffer_size=134217728`（128 MiB，也是该模式的示例默认值）。实际下载仍受 Java 数组容量（小于 2 GiB）和堆内存限制。 |
| `delayed` | `enableDelayedAuthenticationMode(true)` | 流式读取大对象，不缓冲整个对象。**在无错误读到 EOF 之前，已经读到的明文尚未通过认证，不得使用。** |

示例先在目标目录写临时文件，完整认证通过后才移动到目标路径，失败时尝试清理临时文件。请使用可信目录，因为延迟认证模式的临时文件可能含有未认证的明文。延迟认证默认关闭，需要支持流式 GCM 解密的提供者（默认用 Bouncy Castle），缓冲超限不会自动切换。

`Async` 示例使用 `OSSEncryptionClient.forAsync(OSSAsyncClient, EncryptionConfiguration)`，并显式配置 `ContentEncryptionAlgorithm.AES_GCM`。异步 PUT、分片上传和 GET 均返回 `CompletableFuture`，网络请求由 `OSSAsyncClient` 执行。分片上传须等上一片成功后再提交下一片。异步 GCM GET 要求传输层支持流式响应，默认 Apache 异步传输已支持；不支持时不会退回同步 GET 或在传输层缓冲完整响应。返回的正文仍是 `InputStream`，使用后须关闭结果；延迟认证模式下须无错误地读到 EOF 后才能使用明文。

若需要强制密钥承诺，在 `EncryptionConfiguration.algorithm(...)` 中选择 `ContentEncryptionAlgorithm.AES_GCM_WITH_KEY_COMMITMENT`。同步和异步的 PUT、顺序分片上传与整对象 GET 均支持该模式。它将 `x-oss-meta-client-side-encryption-cek-alg` 的值写为 `AES-256-GCM-HKDF-SHA512-COMMIT-KEY,gcm-commit-v1`，兼容读取早期独立 `format` 字段的承诺对象，不改变默认的 `AES_CTR`。启用后拒绝读取没有密钥承诺的对象；存量对象应使用原算法读取或重新加密。该格式与 S3 Encryption Client 不互通。

`gcm-commit-v1` 以每次加密随机生成的消息 ID 作为盐，用 HKDF-SHA-512 从数据密钥分别派生承诺值和正文密钥。SDK 把消息 ID 和承诺值存入对象元数据，下载时只解包数据密钥，重算承诺值；不匹配时在读取正文进行解密之前拒绝。承诺校验不绑定桶名或对象名，也不代替 GCM 标签认证；延迟认证仍须无错误地读到 EOF。

`RsaMasterCipher` 继续使用 PKCS#1 v1.5；`OaepRsaMasterCipher` 使用 OAEP-SHA-256（MGF1 同样使用 SHA-256）。私钥保存在 KMS 时，可用 `ofSha256WithRemoteDecryptor` 配置 RSA 公钥和解包回调。回调使用应用的 RAM 角色调用 [KMS AsymmetricDecrypt](https://help.aliyun.com/zh/kms/key-management-service/developer-reference/api-kms-2016-01-20-asymmetricdecrypt)，传入匹配的密钥 ID 和版本，算法为 `RSAES_OAEP_SHA_256`；将收到的原始密文字节编码为 Base64 传给 KMS，再解码返回的 `Plaintext`。无 KDF 的 `AES_GCM` 分别解包数据密钥和 nonce；`AES_GCM_WITH_KEY_COMMITMENT` 只解包数据密钥。两种模式都无须导出私钥。

使用 AES-GCM 或 RSA-OAEP 不代表 SDK 已通过 FIPS 认证。需要符合 FIPS 140-3 时，请单独核验部署所用密码模块的证书和批准运行模式。

## 更多示例
请参看`samples`目录

### 运行示例
> - 进入示例程序目录 `samples`。
> - 编译示例代码 `mvn clean package`。
> - 通过环境变量，配置访问凭证, `export OSS_ACCESS_KEY_ID="your access key id"`, `export OSS_ACCESS_KEY_SECRET="your access key secrect"`。
> - 以 ListBuckets 为例，执行 `java -jar target/oss-example-1.0.jar ListBuckets --region cn-hangzhou`。


## 许可协议
> - Apache-2.0, 请参阅 [许可文件](LICENSE)
