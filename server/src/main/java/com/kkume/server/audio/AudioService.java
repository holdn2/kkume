package com.kkume.server.audio;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.regex.Pattern;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.kkume.server.dream.Dream;
import com.kkume.server.dream.DreamRepository;
import com.kkume.server.dream.SttStatus;
import com.kkume.server.job.Job;
import com.kkume.server.job.JobRepository;
import com.kkume.server.job.JobType;
import com.kkume.server.job.SttProperties;
import com.kkume.server.user.AccountGuard;

/**
 * 오디오 업로드와 변환 상태. 계약은 문서 039(모바일 040에서 수용).
 *
 * <p><b>서버가 기록에 쓰는 것은 {@code audio_url} · {@code stt_status} · {@code updated_at}뿐이다.</b>
 * {@code text}와 {@code client_updated_at}은 어디서도 바꾸지 않는다 — 합치기는 앱의 몫이고,
 * 동기화의 "늦은 쪽이 이긴다"가 기기 시계만 보게 하기 위해서다.
 */
@Service
public class AudioService {

	/** 키의 마지막 조각. {@link #prepareUpload}가 만드는 모양이다 */
	/**
	 * 한 기록에 올라가 있되 아직 {@code complete}가 안 된 파일의 상한(문서 105 R3). 업로드 자리는 요청마다 새 키라
	 * 막지 않으면 한 기록으로 파일을 끝없이 쌓을 수 있다. 정상이면 하나다 — {@code complete} 응답을 잃고 다시 올리는 경우까지 셋
	 */
	static final int MAX_PENDING_UPLOADS = 3;

	private static final Pattern RANDOM_PART = Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\.(m4a|wav)");

	private final DreamRepository dreams;

	private final JobRepository jobs;

	private final AudioStorage storage;

	private final AudioProperties properties;

	private final TransactionTemplate transactions;

	private final SttProperties stt;

	private final AccountGuard accounts;

	public AudioService(DreamRepository dreams, JobRepository jobs, AudioStorage storage, AudioProperties properties,
			TransactionTemplate transactions, SttProperties stt, AccountGuard accounts) {
		this.accounts = accounts;
		this.dreams = dreams;
		this.jobs = jobs;
		this.storage = storage;
		this.properties = properties;
		this.transactions = transactions;
		this.stt = stt;
	}

	/**
	 * ② 업로드 자리를 준다. {@code format}이 비어 있으면 m4a 다(형식을 보내지 않던 앱).
	 *
	 * @param bytes 올릴 파일 크기. <b>있어야 한다</b> — 서명에 넣어 그 크기만 받는다(문서 105 R3). 크기 없이 주면 큰 파일을
	 *     얼마든지 올려 둘 수 있다. 앱은 OTA c8474017(앱 #179)부터 보낸다
	 */
	public UploadTicket prepareUpload(UUID userId, String dreamId, String format, Long bytes) {
		AudioFormat audioFormat = AudioFormat.of(format)
			.orElseThrow(() -> new AudioApiException(HttpStatus.BAD_REQUEST, "unsupported_format", "받지 않는 녹음 형식이에요"));
		if (bytes == null || bytes <= 0) {
			throw new AudioApiException(HttpStatus.BAD_REQUEST, "invalid_size", "녹음 파일 크기가 맞지 않아요");
		}
		if (bytes > this.properties.maxBytes()) {
			throw new AudioApiException(HttpStatus.CONTENT_TOO_LARGE, "audio_too_large", "파일이 너무 커요");
		}
		Dream dream = this.transactions.execute(status -> {
			// 삭제가 시작된 뒤에는 새 URL 을 내주지 않는다(문서 066)
			this.accounts.lockActive(userId);
			return owned(userId, this.dreams.findById(dreamId).orElse(null));
		});
		notDeleted(dream);
		if (dream.getDurationMs() == null) {
			// audio_path 는 있는데 duration_ms 가 없으면 stop() 전에 죽은 녹음이다. 변환도 실패한다
			throw new AudioApiException(HttpStatus.CONFLICT, "recording_unfinished", "끝나지 않은 녹음이에요");
		}
		if (dream.getAudioUrl() != null) {
			throw new AudioApiException(HttpStatus.CONFLICT, "audio_exists", "이미 올라간 오디오가 있어요");
		}
		if (this.storage.list(prefix(userId, dreamId)).size() >= MAX_PENDING_UPLOADS) {
			// 오래 남은 것은 AudioSweeper 가 지운다
			throw new AudioApiException(HttpStatus.TOO_MANY_REQUESTS, "too_many_uploads", "올리다 만 녹음이 많아요. 잠시 뒤 다시 해 주세요");
		}
		// 요청마다 새 키를 만든다. 오래된 URL 이 늦게 도착해도 나중 업로드를 덮지 못한다
		String key = prefix(userId, dreamId) + UUID.randomUUID() + audioFormat.extension();
		AudioStorage.Ticket ticket = this.storage.presignUpload(key, audioFormat.contentType(), bytes);
		return new UploadTicket(ticket.url(), "PUT", ticket.headers(), key, ticket.expiresAt());
	}

	/** ④ 다 올렸다. 파일이 실제로 있는지 본 뒤에만 audio_url 을 채운다. 같은 요청을 두 번 보내도 된다 */
	public String complete(UUID userId, String dreamId, String key) {
		// 기록이 내 것인지부터 본다. 남의 기록이면 키가 맞든 틀리든 "없음"이다
		Dream before = this.transactions.execute(status -> owned(userId, this.dreams.findById(dreamId).orElse(null)));

		String prefix = prefix(userId, dreamId);
		if (key == null || !key.startsWith(prefix) || !RANDOM_PART.matcher(key.substring(prefix.length())).matches()) {
			// S3 확인보다 먼저 한다. 남의 경로를 넣어 그 파일이 있는지 떠보는 데 쓰이지 않게 한다
			throw new AudioApiException(HttpStatus.BAD_REQUEST, "key_mismatch", "이 기록의 업로드 경로가 아니에요");
		}

		// 이미 끝난 요청이면 S3 를 다시 두드리지 않는다(응답 유실 뒤 재전송)
		String location = this.storage.location(key);
		if (location.equals(before.getAudioUrl())) {
			return before.getSttStatus().code();
		}

		// S3 확인은 트랜잭션 밖에서 한다. 외부 호출 동안 행 잠금을 쥐고 있지 않는다
		OptionalLong size = this.storage.sizeOf(key);
		if (size.isEmpty()) {
			throw new AudioApiException(HttpStatus.UNPROCESSABLE_CONTENT, "upload_missing", "올라간 파일이 없어요");
		}
		if (size.getAsLong() > this.properties.maxBytes()) {
			this.storage.delete(key);
			throw new AudioApiException(HttpStatus.CONTENT_TOO_LARGE, "audio_too_large", "파일이 너무 커요");
		}

		return this.transactions.execute(status -> {
			this.accounts.lockActive(userId);
			Dream dream = owned(userId, this.dreams.findForUpdate(dreamId).orElse(null));
			if (location.equals(dream.getAudioUrl())) {
				return dream.getSttStatus().code();
			}
			notDeleted(dream);
			if (dream.getAudioUrl() != null) {
				throw new AudioApiException(HttpStatus.CONFLICT, "audio_exists", "이미 올라간 오디오가 있어요");
			}
			// 잠금 안에서 한 번 더 본다. 밖에서 본 뒤 정리 작업(AudioSweeper)이 지웠을 수 있다 — 같은 행을 잡으므로 이 뒤로는 못 지운다
			if (this.storage.sizeOf(key).isEmpty()) {
				throw new AudioApiException(HttpStatus.UNPROCESSABLE_CONTENT, "upload_missing", "올라간 파일이 없어요");
			}
			Instant now = Instant.now();
			// 둘 다 updated_at 을 올린다 — 받기에 다시 내려가 앱이 audioUrl 이 채워진 것을 안다
			dream.attachAudio(location, now);
			if (!this.stt.enqueue()) {
				// 받아쓰기는 녹음하는 동안 기기가 끝냈다(문서 048). 녹음은 대조용 사본이라 변환할 것이 없다
				return dream.getSttStatus().code();
			}
			dream.changeSttStatus(SttStatus.PENDING, now);
			this.jobs.save(new Job(JobType.STT, dreamId, userId, now));
			return SttStatus.PENDING.code();
		});
	}

	/** ⑦ 변환 상태와 원문 */
	public SttView stt(UUID userId, String dreamId) {
		return this.transactions.execute(status -> {
			Dream dream = withAudio(owned(userId, this.dreams.findById(dreamId).orElse(null)));
			Job job = this.jobs.findByDreamIdAndType(dreamId, JobType.STT).orElse(null);
			SttStatus stt = dream.getSttStatus();
			return new SttView(stt.code(),
					stt == SttStatus.DONE && job != null ? job.getResult() : null,
					// 자동 재시도 중에 남은 오류는 보여 주지 않는다. 앱에는 아직 pending 이다
					stt == SttStatus.FAILED && job != null ? job.getError() : null,
					job == null ? 0 : job.getAttempts(),
					job == null ? dream.getUpdatedAt() : job.getUpdatedAt());
		});
	}

	/**
	 * 녹음을 내려받을 주소(문서 117 S4b). 새 기기에서 로그인하면 서버에 올라간 녹음을 되받는다 — 받기 응답의
	 * {@code audioUrl}은 저장 위치일 뿐 내려받을 수 있는 주소가 아니다.
	 *
	 * <p>파일이 정말 있는지 S3 에 한 번 묻는다. 기록에는 적혀 있는데 파일이 없으면(손으로 지움 등) 서명만 주면 앱은
	 * S3 의 403 을 받아 원인을 알 수 없다. 그 크기를 함께 주어 앱이 다 받았는지 맞춰 볼 수 있게 한다.
	 */
	public DownloadTicket download(UUID userId, String dreamId) {
		Dream dream = this.transactions.execute(status -> owned(userId, this.dreams.findById(dreamId).orElse(null)));
		notDeleted(dream);
		withAudio(dream);
		// 이 기록의 경로 · complete 가 받는 키 모양(UUID.m4a|wav)이 아니면 내주지 않는다. audio_url 은 서버만 쓰지만,
		// 남의 파일이나 모양 밖 파일을 서명하는 길을 아예 두지 않는다 — 모양 밖이면 확장자도 믿을 수 없다(Codex 리뷰)
		String prefix = prefix(userId, dreamId);
		String key = this.storage.keyOf(dream.getAudioUrl())
			.filter(k -> k.startsWith(prefix) && RANDOM_PART.matcher(k.substring(prefix.length())).matches())
			.orElseThrow(AudioService::audioMissing);
		OptionalLong size;
		AudioStorage.Download signed;
		try {
			size = this.storage.sizeOf(key);
			if (size.isEmpty()) {
				throw audioMissing();
			}
			signed = this.storage.presignDownload(key);
		}
		catch (AudioApiException ex) {
			throw ex;
		}
		catch (RuntimeException ex) {
			// S3 가 잠깐 안 되거나 서명할 자격증명을 못 얻은 것. 앱이 다시 해 볼 수 있게 500 이 아니라 503 으로(Codex 리뷰)
			throw new AudioApiException(HttpStatus.SERVICE_UNAVAILABLE, "audio_unavailable", "녹음 저장소에 잠시 닿지 못했어요. 잠시 뒤 다시 해 주세요");
		}
		AudioFormat format = key.endsWith(AudioFormat.WAV.extension()) ? AudioFormat.WAV : AudioFormat.M4A;
		return new DownloadTicket(signed.url(), format.code(), size.getAsLong(), signed.expiresAt());
	}

	private static AudioApiException audioMissing() {
		return new AudioApiException(HttpStatus.NOT_FOUND, "audio_missing", "녹음 파일을 찾지 못했어요");
	}

	/** 실패한 변환을 다시 줄 세운다 */
	public String retry(UUID userId, String dreamId) {
		return this.transactions.execute(status -> {
			this.accounts.lockActive(userId);
			Dream dream = withAudio(owned(userId, this.dreams.findForUpdate(dreamId).orElse(null)));
			notDeleted(dream);
			SttStatus stt = dream.getSttStatus();
			if (stt == SttStatus.DONE) {
				throw new AudioApiException(HttpStatus.CONFLICT, "already_done", "이미 변환이 끝났어요");
			}
			if (stt == SttStatus.PENDING) {
				return stt.code();
			}
			Instant now = Instant.now();
			Job job = this.jobs.findByDreamIdAndType(dreamId, JobType.STT)
				.orElseGet(() -> this.jobs.save(new Job(JobType.STT, dreamId, userId, now)));
			job.retry(now);
			dream.changeSttStatus(SttStatus.PENDING, now);
			return SttStatus.PENDING.code();
		});
	}

	/**
	 * 남의 기록도 "없음"으로 답한다. 동기화의 {@code not_owned}와 일부러 다르다 —
	 * 여기는 기록 하나를 경로로 가리키는 자리라, 구분해 주면 그 id 가 있는지 떠볼 수 있다.
	 */
	private static Dream owned(UUID userId, Dream dream) {
		if (dream == null || !dream.getUserId().equals(userId)) {
			throw new AudioApiException(HttpStatus.NOT_FOUND, "dream_not_found", "기록을 찾지 못했어요");
		}
		return dream;
	}

	private static Dream withAudio(Dream dream) {
		if (dream.getAudioUrl() == null) {
			throw new AudioApiException(HttpStatus.NOT_FOUND, "no_audio", "올라간 오디오가 없어요");
		}
		return dream;
	}

	/**
	 * 지운 기록에는 자리를 주지도, 줄을 세우지도 않는다. 이미 줄에 있는 작업은 일꾼이 건너뛴다
	 * ({@link com.kkume.server.job.JobRepository#lockNext}) — 되살리면 그때 잡힌다.
	 */
	private static void notDeleted(Dream dream) {
		if (dream.isDeleted()) {
			throw new AudioApiException(HttpStatus.CONFLICT, "dream_deleted", "지운 기록이에요");
		}
	}

	/**
	 * 기록 id 는 기기가 만든 문자열이라 {@code /}가 들어오면 다른 기록의 경로와 겹칠 수 있다. 인코딩해서 막는다.
	 * 앱은 이 키를 해석하지 않고 {@code complete}에 그대로 돌려주기만 한다.
	 */
	static String prefix(UUID userId, String dreamId) {
		return "audio/" + userId + "/" + URLEncoder.encode(dreamId, StandardCharsets.UTF_8) + "/";
	}

	public record UploadTicket(String uploadUrl, String method, Map<String, String> headers, String key,
			Instant expiresAt) {
	}

	/**
	 * @param downloadUrl 서명된 GET 주소. 헤더 없이 그대로 받는다
	 * @param format {@code "m4a"} · {@code "wav"} — 기기에 저장할 확장자
	 * @param bytes 파일 크기. 받은 크기와 맞춰 본다
	 * @param expiresAt 이 시각이 지나면 주소가 듣지 않는다. 그때는 다시 묻는다
	 */
	public record DownloadTicket(String downloadUrl, String format, long bytes, Instant expiresAt) {
	}

	public record SttView(String status, String text, String error, int attempts, Instant updatedAt) {
	}
}
