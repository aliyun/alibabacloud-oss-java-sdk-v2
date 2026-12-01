# ChangeLog - Alibaba Cloud OSS SDK For Java V2

## 版本号：0.6.2 日期：2026-12-01
### 变更内容
- Feature：Support schemaV2 in CreateTable of table bucket
- Fix：Encode copier tagging keys and values for multipart copy
- Fix：Wait for upload and download workers before returning on failure
- Fix：Cancel the Apache 5 request on abort()

## 版本号：0.6.1 日期：2026-10-19
### 变更内容
- Feature：Add metadata table api
- Feature：Add vector fusion
- Feature：Add agentic quota
- Feature：Support client-level DefaultRequestHeaders config
- Feature：Support HTTP proxy configuration
- Update：Encode string request bodies as UTF-8 in Apache transports
- Update：Align lifecycle date fields

## 版本号：0.6.0 日期：2026-08-27
### 变更内容
- Feature：Add agentic bucket
- Update：Extend InsightsImage configuration in dataprocess client

## 版本号：0.5.1 日期：2026-07-24
### 变更内容
- Feature：Add bucketArn field to IndexSummary in vectors client
- Feature：Add dayOfMonth field to Inventory's frequency
- Update：Use DateUtils RFC 822 formatter in signers

## 版本号：0.5.0 日期：2026-06-26
### 变更内容
- Feature：Add select object api
- Feature：Add bucket https config api
- Feature：Add client-side encryption
- Feature：Dataprocess client supports more apis
- Break Change: Adjusted model fields in dataprocess client to match updated server response schema.

## 版本号：0.4.1 日期：2026-06-10
### 变更内容
- Update：Replace synchronized with ReentrantLock in ExecuteStack
- Update：Remove blocking in async retry by using ScheduledExecutorService
- Update：Serialize xml body to bytes for DataPipeline
- Update：Handle executor shutdown gracefully in async retry
- Update：Improve Uploader resource cleanup and utility null safety
- Doc：Add Javadoc for ClientBuilder interfaces

## 版本号：0.4.0 日期：2026-04-28
### 变更内容
- Feature：Add tables bucket
- Feature：Add Downloader, Uploader and Copier
- Feature：Data process client supports data pipeline api
- Feature：Add DoDataPipeLineAction api
- Feature：Add DoMetaQueryAction api
- Update：Support returning part size, CRC64, and LastModified in ListParts
- Fix SceneElement.frameTimes parsing error

## 版本号：0.3.2 日期：2026-03-27
### 变更内容
- Feature：Add bucket request payment api
- Feature：Add access point for object process api
- Feature：Add object worm api
- Feature：Add data process client
- Update：compatibility with Apache HttpClient 5.3/5.4

## 版本号：0.3.1 日期：2026-01-30
### 变更内容
- Feature：Add access point api
- Feature：Add bucket inventory api
- Feature：Add bucket meta query api
- Feature：Add bucket archive direct read api
- Feature：Add bucket worm api

## 版本号：0.3.0 日期：2025-12-25
### 变更内容
- Feature：Supports api-level ReadWriteTimeout
- Feature：Add bucket transfer acceleration api
- Feature：Add bucket lifecycle api
- Feature：Add bucket cname api
- Feature：Add bucket website api
- Feature：Add bucket overwrite config api
- Fix：Change the type of distance from int to float

## 版本号：0.2.0-beta 日期：2025-11-07
### 变更内容
- Feature：Add process object api
- Feature：Add seal append object api
- Feature：Add vectors bucket api
- Feature：Add bucket logging api
- Feature：Add bucket policy api
- Feature：Add bucket public access block api
- Feature：Add public access block api
- Feature：Add bucket referer api
- Feature：Add bucket access monitor api
- Feature：Add bucket tags api
- Feature：Add bucket resource group api
- Feature：Add bucket encryption api
- Feature：Add bucket data redundancy transition api
- Update：Normalize parameter naming
- Fix：Returns callback result

## 版本号：0.1.0-beta1 日期：2025-08-29
### 变更内容
- Feature：Add credentials provider
- Feature：Add retryer
- Feature：Add signer
- Feature：Add Apache httpclient 4.x and Apache httpclient 5.x
- Feature：Add bucket's basic api
- Feature：Add bucket acl api
- Feature：Add bucket cors api
- Feature：Add bucket versioning api
- Feature：Add object's api
- Feature：Add region's api
- Feature：Add service's api
- Feature：Add doesObjectExist/doesBucketExist api
- Feature：Add putObjectFromFile/getObjectToFile api
- Feature：Add presigner
- Feature：Add paginator
- Feature：Add sync and async Client