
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

GCM 为每个对象生成独立的数据密钥和 96 位随机 nonce。新对象写入 `x-oss-meta-client-side-encryption-cek-alg: AES/GCM/NoPadding,gcm-tail-v1`，正文末尾追加一个 16 字节认证标签，不再写独立的 `format` 或 `tag` 元数据。不支持使用独立 `format` 或元数据标签的未发布草稿格式。不支持 GCM 的旧版 SDK 无法读取这些对象。该信封与 AWS 不互通。

- **上传：**`putObject` 流式处理已知长度的正文，不整对象缓冲，不接受调用方提供的 `Content-MD5`。空对象使用 `putObject`；超过单次 PUT 长度限制时，请使用分片上传。分片初始化时填写明文的 `csePartSize` 和 `cseDataSize`，在同一个客户端实例中将返回的 `CSEContext` 传给 `uploadPart`，从第 1 片开始顺序上传。非末片须按 16 字节对齐，只有末片附加标签；完成时提交每片成功回执中的片号和 ETag。上传不受 64 MiB 下载限制，仍须遵守 OSS 接口和 GCM 长度限制。
- **失败处理：**GCM 请求体不可重放。分片开始后失败须中止并重新发起；完成结果不确定时，先查询服务端对象状态。暂不提供自动分片或跨进程续传。
- **下载：**需要正文认证的 GCM GET 要求返回完整对象和 `Content-Length`，不支持服务端内容处理或 `partNumber`。读取 CTR 对象请使用 CTR 配置。
- **同步 Range GET（显式开启）：**普通 GCM 和承诺 GCM 都可配置 `enableUnauthenticatedGcmRangeReads(true)`，再通过 `GetObjectRequest.range("bytes=10-20")` 或 `range("bytes=10-")` 指定单段范围。不支持后缀或多段范围。范围按明文字节计算；`body()`、`Content-Length` 和 `Content-Range` 均不包含 16 字节尾标签。终点超出末尾时截断，起点到达或超出末尾时拒绝。**返回的明文未经正文认证，没有 `verify()` 方法。** 承诺格式仍校验密钥承诺。该选项不能与事后认证同时启用，不影响整对象认证，也不会开启异步 Range GET。

GCM 示例运行时需要 Bouncy Castle（`org.bouncycastle:bcprov-jdk18on`），`samples/pom.xml` 已声明该依赖。如果手工配置 Java 类路径，请将对应的 JAR 加入类路径。

`ClientGcmPutObject`、`ClientGcmMultipartUpload` 及对应的 `Async` 示例只上传，只需要公钥。下载已存在的对象请单独运行 `ClientGcmGetObject` 或 `ClientGcmGetObjectAsync`，传入 `--region`、`--bucket`、`--key`、`--private_key`（匹配的 RSA PKCS#8 PEM）和 `--download_path`（尚不存在的本地目标文件）。两种下载示例均可选以下模式：

| `--download_mode` | SDK 配置 | 适用场景 |
| --- | --- | --- |
| `default`（可省略） | 无需设置 | 先认证再返回明文。加密响应体须不超过 64 MiB，`gcm-tail-v1` 的 16 字节尾标签计入上限。 |
| `larger-buffer` | `setBufferSize(long)` | 对更大的对象仍先认证再返回明文。下载 100 MiB 原文件时可传 `--download_buffer_size=134217728`（128 MiB，也是该模式的示例默认值）。实际下载仍受 Java 数组容量（小于 2 GiB）和堆内存限制。 |
| `delayed` | 同步：`enablePostDownloadAuthentication(true)`；异步：`getObjectToSinkAsync(...)` | 完整读取或转写后显式调用 `verify()`。EOF、关闭和转写 Future 成功均**不代表明文已通过认证**。 |

同步和异步下载示例都在目标目录暂存明文，认证通过后原子发布且不覆盖已有目标，要求文件系统支持硬链接。请使用可信目录。如果业务代码允许同步下载原子替换已有目标，可使用 `GcmDownloads.ensureWrite(...)`。64 MiB 仅限制默认缓冲下载，不限制上传或显式事后模式；事后模式仍受 GCM、加密提供者和资源限制。缓冲超限不会自动切换模式。

`Async` 示例使用 `OSSEncryptionClient.forAsync(OSSAsyncClient, EncryptionConfiguration)`。分片上传须等上一片成功后再提交下一片。异步 GCM 下载请使用默认 Apache 传输。不具备 SDK 内部响应 consumer supplier 支持的传输，会在发出请求前被拒绝。`getObjectAsync()` 认证成功后才返回内存正文；`getObjectToSinkAsync(...)` 先将密文暂存到磁盘，再由工作线程向 `WritableByteChannel` 转写明文。结果不暴露下载流，使用方必须调用 `verify()` 并在用完后关闭结果。取消或 Future 提前完成（包括 Java 9+ 的 `orTimeout()`）会停止接收及后续明文转写。SDK 会关闭由它负责释放的 sink（包括终止后才返回的 sink），但不会等待关闭完成。调用方自行管理的 sink 不会被 SDK 主动关闭或中断；如有阻塞写入，须由调用方解除阻塞。认证失败不会回滚普通 sink。

若需要强制密钥承诺，在 `EncryptionConfiguration.algorithm(...)` 中选择 `ContentEncryptionAlgorithm.AES_GCM_WITH_KEY_COMMITMENT`。同步和异步的 PUT、顺序分片上传与整对象 GET 均支持该模式。新对象将 `x-oss-meta-client-side-encryption-cek-alg` 写为 `AES-256-GCM-HKDF-SHA512-COMMIT-KEY,gcm-commit-v2`，并在 `x-oss-meta-client-side-encryption-start` 中保存 `Base64(messageId),Base64(commitment)`。不支持未发布的 `gcm-commit-v1` 信封。开启 GCM 写入前，请确保所有读端均支持所选格式。默认的 `AES_CTR` 不变。启用后拒绝读取没有密钥承诺的对象；存量对象应使用原算法读取或重新加密。该格式与 S3 Encryption Client 不互通。

承诺模式用 HKDF-SHA-512 分别派生承诺值和正文密钥。下载时验证解包后的数据密钥与保存的承诺值相匹配，不匹配则不交付明文。承诺校验不绑定桶名或对象名，也不能代替 GCM 标签认证。提供者可能限制单条 GCM 消息的累计长度（例如 Java 8 SunJCE 约 2 GiB），缩小分片无法绕过。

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
