package com.kkume.server.audio;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 메모리에 두는 가짜 저장소. 앱이 presigned URL 로 PUT 하는 것은 {@link #put}으로 흉내 낸다.
 *
 * <p>진짜 S3 의 서명 · 권한 동작은 여기서 보지 않는다. 그것은 {@link S3AudioStorageTest}(서명)와
 * 실제 버킷에 대한 수동 확인으로 본다.
 */
public class FakeAudioStorage implements AudioStorage {

	private final Map<String, Long> objects = new ConcurrentHashMap<>();

	private final Set<String> deleted = ConcurrentHashMap.newKeySet();

	private final Map<String, Instant> uploadedAt = new ConcurrentHashMap<>();

	/** 마지막 서명에 넣은 크기 */
	public volatile Long lastContentLength;

	/** 앱이 URL 로 파일을 올린 것처럼 만든다 */
	public void put(String key, long size) {
		put(key, size, Instant.now());
	}

	public void put(String key, long size, Instant at) {
		this.objects.put(key, size);
		this.uploadedAt.put(key, at);
	}

	@Override
	public List<Stored> list(String prefix) {
		return this.objects.keySet().stream().filter(k -> k.startsWith(prefix)).sorted()
			.map(k -> new Stored(k, this.uploadedAt.getOrDefault(k, Instant.now()))).toList();
	}

	public boolean wasDeleted(String key) {
		return this.deleted.contains(key);
	}

	@Override
	public Ticket presignUpload(String key, String contentType, Long contentLength) {
		this.lastContentLength = contentLength;
		return new Ticket("https://fake-bucket.example/" + key + "?X-Amz-Signature=fake",
				Map.of("Content-Type", contentType), Instant.now().plusSeconds(900));
	}

	@Override
	public Download presignDownload(String key) {
		return new Download("https://fake-bucket.example/" + key + "?X-Amz-Signature=fake-get", Instant.now().plusSeconds(900));
	}

	@Override
	public java.util.Optional<String> keyOf(String location) {
		String prefix = location("");
		return location != null && location.startsWith(prefix) && location.length() > prefix.length()
				? java.util.Optional.of(location.substring(prefix.length())) : java.util.Optional.empty();
	}

	private volatile boolean failReads;

	/** 다음 {@link #sizeOf}부터 S3 가 안 되는 것처럼 던진다 */
	public void failReads(boolean fail) {
		this.failReads = fail;
	}

	@Override
	public OptionalLong sizeOf(String key) {
		if (this.failReads) {
			throw new IllegalStateException("가짜 S3 실패");
		}
		Long size = this.objects.get(key);
		return size == null ? OptionalLong.empty() : OptionalLong.of(size);
	}

	@Override
	public void delete(String key) {
		this.objects.remove(key);
		this.deleted.add(key);
	}

	private volatile boolean failDeletes;

	/** 다음 {@link #deleteAll}부터 실패하게 한다. S3 가 안 될 때 계정이 그대로인지 본다 */
	public void failDeletes(boolean fail) {
		this.failDeletes = fail;
	}

	public boolean has(String key) {
		return this.objects.containsKey(key);
	}

	@Override
	public void deleteAll(String prefix) {
		if (this.failDeletes) {
			throw new IllegalStateException("가짜 S3 실패");
		}
		this.objects.keySet().removeIf(k -> k.startsWith(prefix));
	}

	@Override
	public String location(String key) {
		return "s3://fake-bucket/" + key;
	}
}
