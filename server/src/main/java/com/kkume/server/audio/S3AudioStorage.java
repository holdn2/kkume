package com.kkume.server.audio;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;

import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.Delete;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectsRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectsResponse;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Response;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.ObjectIdentifier;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;
import software.amazon.awssdk.services.s3.presigner.model.PresignedGetObjectRequest;
import software.amazon.awssdk.services.s3.presigner.model.PresignedPutObjectRequest;
import software.amazon.awssdk.services.s3.presigner.model.PutObjectPresignRequest;

/**
 * S3 에 둔다. 자격증명은 EC2 인스턴스 프로파일에서 온다.
 *
 * <p><b>없는 파일을 403 이 아니라 404 로 받으려면 {@code s3:ListBucket} 권한이 필요하다.</b>
 * 그 권한이 없으면 S3 는 "없음"과 "권한 없음"을 구분해 주지 않는다. 여기서는 404 만 "없음"으로 보고,
 * 403 은 설정 오류라 그대로 던진다 — 권한 문제를 "앱이 안 올렸다"로 조용히 바꾸지 않기 위해서다.
 */
class S3AudioStorage implements AudioStorage {

	private final S3Client s3;

	private final S3Presigner presigner;

	private final AudioProperties properties;

	S3AudioStorage(S3Client s3, S3Presigner presigner, AudioProperties properties) {
		this.s3 = s3;
		this.presigner = presigner;
		this.properties = properties;
	}

	@Override
	public Ticket presignUpload(String key, String contentType, Long contentLength) {
		PutObjectRequest put = PutObjectRequest.builder()
			.bucket(this.properties.bucket())
			.key(key)
			.contentType(contentType)
			.contentLength(contentLength)
			.build();
		PresignedPutObjectRequest signed = this.presigner.presignPutObject(PutObjectPresignRequest.builder()
			.signatureDuration(this.properties.uploadTtl())
			.putObjectRequest(put)
			.build());
		// host 는 URL 에 들어 있어 앱이 따로 붙일 필요가 없다. 앱에 넘길 것은 Content-Type 하나다
		return new Ticket(signed.url().toString(), Map.of("Content-Type", contentType),
				signed.expiration());
	}

	@Override
	public Download presignDownload(String key) {
		PresignedGetObjectRequest signed = this.presigner.presignGetObject(GetObjectPresignRequest.builder()
			.signatureDuration(this.properties.downloadTtl())
			.getObjectRequest(GetObjectRequest.builder().bucket(this.properties.bucket()).key(key).build())
			.build());
		return new Download(signed.url().toString(), signed.expiration());
	}

	@Override
	public Optional<String> keyOf(String location) {
		String prefix = location("");
		return location != null && location.startsWith(prefix) && location.length() > prefix.length()
				? Optional.of(location.substring(prefix.length())) : Optional.empty();
	}

	@Override
	public List<Stored> list(String prefix) {
		List<Stored> found = new ArrayList<>();
		String token = null;
		do {
			ListObjectsV2Response page = this.s3.listObjectsV2(ListObjectsV2Request.builder()
				.bucket(this.properties.bucket()).prefix(prefix).continuationToken(token).build());
			page.contents().forEach(o -> found.add(new Stored(o.key(), o.lastModified())));
			token = Boolean.TRUE.equals(page.isTruncated()) ? page.nextContinuationToken() : null;
		}
		while (token != null);
		return found;
	}

	@Override
	public OptionalLong sizeOf(String key) {
		try {
			Long length = this.s3.headObject(HeadObjectRequest.builder().bucket(this.properties.bucket()).key(key).build())
				.contentLength();
			return length == null ? OptionalLong.empty() : OptionalLong.of(length);
		}
		catch (NoSuchKeyException ex) {
			return OptionalLong.empty();
		}
		catch (S3Exception ex) {
			if (ex.statusCode() == 404) {
				return OptionalLong.empty();
			}
			throw ex;
		}
	}

	@Override
	public void delete(String key) {
		this.s3.deleteObject(DeleteObjectRequest.builder().bucket(this.properties.bucket()).key(key).build());
	}

	@Override
	public void deleteAll(String prefix) {
		String token = null;
		do {
			ListObjectsV2Response page = this.s3.listObjectsV2(ListObjectsV2Request.builder()
				.bucket(this.properties.bucket()).prefix(prefix).continuationToken(token).build());
			List<ObjectIdentifier> keys = page.contents().stream()
				.map(o -> ObjectIdentifier.builder().key(o.key()).build())
				.toList();
			if (!keys.isEmpty()) {
				// 한 번에 1,000개까지 받는다. 목록 한 쪽도 1,000개라 쪽마다 한 번이다
				DeleteObjectsResponse result = this.s3.deleteObjects(DeleteObjectsRequest.builder()
					.bucket(this.properties.bucket()).delete(Delete.builder().objects(keys).quiet(true).build()).build());
				if (!result.errors().isEmpty()) {
					throw new IllegalStateException("녹음 파일을 지우지 못했습니다: " + result.errors().get(0).code());
				}
			}
			token = Boolean.TRUE.equals(page.isTruncated()) ? page.nextContinuationToken() : null;
		}
		while (token != null);
	}

	@Override
	public String location(String key) {
		return "s3://" + this.properties.bucket() + "/" + key;
	}
}
