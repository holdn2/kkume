package com.kkume.server.audio;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.support.TransactionTemplate;

import com.kkume.server.TestcontainersConfiguration;
import com.kkume.server.auth.GoogleTokenVerifier;
import com.kkume.server.auth.SocialIdentity;
import com.kkume.server.dream.Dream;
import com.kkume.server.dream.DreamRepository;
import com.kkume.server.job.JobRepository;
import com.kkume.server.job.JobStatus;
import com.kkume.server.job.JobType;
import com.kkume.server.job.SttException;
import com.kkume.server.job.SttProperties;
import com.kkume.server.job.SttTranscriber;
import com.kkume.server.job.SttWorker;
import com.kkume.server.user.Provider;

/**
 * 오디오 업로드 → 변환 작업 → 상태 조회를 로그인부터 끝까지 돌린다. 계약은 문서 039.
 *
 * <p>여기서 가장 중요한 것은 <b>서버가 기록의 {@code text}와 {@code clientUpdatedAt}을 건드리지 않는가</b>다.
 * 건드리면 변환 도중 사용자가 고친 글과 부딪혀 둘 중 하나가 사라진다(039 C1).
 *
 * <p>일꾼은 자동으로 돌지 않게 끄고({@code worker-enabled=false}) {@link SttWorker#runOnce()}를 직접 부른다.
 * 실패 뒤 기다리는 시간도 0으로 둬서 곧바로 다시 잡히게 한다.
 */
@Import({ TestcontainersConfiguration.class, AudioApiTest.Fakes.class })
@SpringBootTest(properties = { "kkume.stt.worker-enabled=false", "kkume.stt.backoff=0s", "kkume.stt.enqueue=true" })
@AutoConfigureMockMvc
class AudioApiTest {

	@TestConfiguration(proxyBeanMethods = false)
	static class Fakes {

		@Bean
		@Primary
		FakeAudioStorage fakeAudioStorage() {
			return new FakeAudioStorage();
		}

		@Bean
		FakeTranscriber fakeTranscriber() {
			return new FakeTranscriber();
		}
	}

	/** 다음 호출에 무엇을 돌려줄지 줄로 세워 둔다. 비어 있으면 호출 자체가 테스트 실수다 */
	static class FakeTranscriber implements SttTranscriber {

		private final Deque<Supplier<String>> next = new ArrayDeque<>();

		void willReturn(String text) {
			this.next.add(() -> text);
		}

		void willFail(String code, boolean retryable) {
			this.next.add(() -> {
				throw new SttException(code, retryable, "가짜 실패");
			});
		}

		@Override
		public String transcribe(String audioLocation) {
			Supplier<String> s = this.next.poll();
			if (s == null) {
				throw new AssertionError("변환기가 예상보다 많이 불렸다: " + audioLocation);
			}
			return s.get();
		}
	}

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private DreamRepository dreams;

	@Autowired
	private JobRepository jobs;

	@Autowired
	private FakeAudioStorage storage;

	@Autowired
	private FakeTranscriber transcriber;

	@Autowired
	private SttWorker worker;

	@Autowired
	private TransactionTemplate transactions;

	@Autowired
	private SttProperties sttProperties;

	@Autowired
	private AudioSweeper sweeper;

	@MockitoBean
	private GoogleTokenVerifier googleVerifier;

	private String token;

	@BeforeEach
	void login() throws Exception {
		this.token = newAccount();
		// 다른 테스트가 줄에 남긴 작업을 비운다. 일꾼은 사용자 구분 없이 가장 오래된 것부터 잡는다
		this.transactions.executeWithoutResult(s -> this.jobs.findAll().forEach(j -> {
			if (j.getStatus() == JobStatus.QUEUED) {
				this.jobs.delete(j);
			}
		}));
	}

	private String newAccount() throws Exception {
		given(this.googleVerifier.verify(anyString()))
			.willReturn(new SocialIdentity(Provider.GOOGLE, "google-sub-" + UUID.randomUUID()));
		String response = this.mockMvc
			.perform(post("/api/auth/google").contentType(MediaType.APPLICATION_JSON).content("{\"idToken\":\"x\",\"consentVersion\":\"2026-10-07\"}"))
			.andExpect(status().isOk())
			.andReturn().getResponse().getContentAsString();
		return JsonPath.read(response, "$.accessToken");
	}

	private static String newId() {
		return Long.toString(System.currentTimeMillis(), 36) + "-" + UUID.randomUUID().toString().substring(0, 6);
	}

	/** 동기화로 기록 행을 올린다(흐름 ①). durationMs 가 없으면 끝나지 않은 녹음이다 */
	private String pushDream(String token, Integer durationMs, Instant deletedAt) throws Exception {
		String id = newId();
		String body = """
				{"dreams":[{"id":"%s","recordedAt":"2026-09-17T01:00:00.000Z","title":"고래 꿈","text":"사용자가 적은 글",
				"durationMs":%s,"deletedAt":%s,"updatedAt":"2026-09-17T01:00:05.123Z"}]}"""
			.formatted(id, durationMs, deletedAt == null ? "null" : "\"" + deletedAt + "\"");
		this.mockMvc.perform(post("/api/sync/dreams").header("Authorization", "Bearer " + token)
			.contentType(MediaType.APPLICATION_JSON).content(body))
			.andExpect(status().isOk());
		return id;
	}

	/**
	 * 이미 올라간 기록을 앱에서 지우거나(deletedAt) 되살린다(null). 동기화로 같은 행을 다시 올리는 것이라
	 * {@code updatedAt} 이 앞선 것(01:00:05)보다 뒤여야 받아들여진다. {@code audioUrl} 은 이 경로에서 바뀌지 않는다
	 */
	private void pushDeletedAt(String token, String id, Instant deletedAt, String updatedAt) throws Exception {
		String body = """
				{"dreams":[{"id":"%s","recordedAt":"2026-09-17T01:00:00.000Z","title":"고래 꿈","text":"사용자가 적은 글",
				"durationMs":60000,"deletedAt":%s,"updatedAt":"%s"}]}"""
			.formatted(id, deletedAt == null ? "null" : "\"" + deletedAt + "\"", updatedAt);
		this.mockMvc.perform(post("/api/sync/dreams").header("Authorization", "Bearer " + token)
			.contentType(MediaType.APPLICATION_JSON).content(body))
			.andExpect(status().isOk());
		assertThat(this.dreams.findById(id).orElseThrow().isDeleted()).isEqualTo(deletedAt != null);
	}

	private ResultActions upload(String token, String id) throws Exception {
		return this.mockMvc.perform(post("/api/dreams/" + id + "/audio/upload").header("Authorization", "Bearer " + token)
			.contentType(MediaType.APPLICATION_JSON).content("{\"bytes\":1000000}"));
	}

	private ResultActions uploadAs(String token, String id, String format) throws Exception {
		return this.mockMvc.perform(post("/api/dreams/" + id + "/audio/upload").header("Authorization", "Bearer " + token)
			.contentType(MediaType.APPLICATION_JSON).content("{\"format\":\"" + format + "\",\"bytes\":1000000}"));
	}

	private ResultActions complete(String token, String id, String key) throws Exception {
		return this.mockMvc.perform(post("/api/dreams/" + id + "/audio/complete").header("Authorization", "Bearer " + token)
			.contentType(MediaType.APPLICATION_JSON).content("{\"key\":\"" + key + "\"}"));
	}

	private ResultActions stt(String token, String id) throws Exception {
		return this.mockMvc.perform(get("/api/dreams/" + id + "/stt").header("Authorization", "Bearer " + token));
	}

	private ResultActions retry(String token, String id) throws Exception {
		return this.mockMvc.perform(post("/api/dreams/" + id + "/stt/retry").header("Authorization", "Bearer " + token));
	}

	private static String json(ResultActions r) throws Exception {
		return r.andReturn().getResponse().getContentAsString();
	}

	/** ② 받고 ③ 올리고 ④ 알린다. 올린 키를 돌려준다 */
	private String uploadAndComplete(String id) throws Exception {
		String key = JsonPath.read(json(upload(this.token, id).andExpect(status().isOk())), "$.key");
		this.storage.put(key, 1_000_000);
		complete(this.token, id, key).andExpect(status().isOk());
		return key;
	}

	// ---------------------------------------------------------------- 흐름

	@Test
	void 업로드_자리는_PUT과_헤더와_이_기록의_키를_준다() throws Exception {
		String id = pushDream(this.token, 60_000, null);
		String r = json(upload(this.token, id).andExpect(status().isOk()));

		assertThat(JsonPath.<String>read(r, "$.method")).isEqualTo("PUT");
		assertThat(JsonPath.<String>read(r, "$.headers['Content-Type']")).isEqualTo("audio/mp4");
		assertThat(JsonPath.<String>read(r, "$.key")).startsWith("audio/").contains("/" + id + "/").endsWith(".m4a");
		assertThat(JsonPath.<String>read(r, "$.uploadUrl")).isNotBlank();
		assertThat(JsonPath.<String>read(r, "$.expiresAt")).isNotBlank();
	}

	/** 받아쓰기 녹음(문서 048)은 WAV 로만 남는다. 서명의 Content-Type 과 키의 확장자가 형식을 따라간다 */
	@Test
	void 형식을_WAV로_알리면_WAV로_서명하고_complete도_받는다() throws Exception {
		String id = pushDream(this.token, 60_000, null);
		String r = json(uploadAs(this.token, id, "wav").andExpect(status().isOk()));

		assertThat(JsonPath.<String>read(r, "$.headers['Content-Type']")).isEqualTo("audio/wav");
		String key = JsonPath.read(r, "$.key");
		assertThat(key).endsWith(".wav");

		this.storage.put(key, 1_000_000);
		complete(this.token, id, key).andExpect(status().isOk());
		assertThat(this.dreams.findById(id).orElseThrow().getAudioUrl()).endsWith(".wav");
	}

	@Test
	void 형식을_m4a로_알려도_지금과_같다() throws Exception {
		String id = pushDream(this.token, 60_000, null);
		String r = json(uploadAs(this.token, id, "m4a").andExpect(status().isOk()));

		assertThat(JsonPath.<String>read(r, "$.headers['Content-Type']")).isEqualTo("audio/mp4");
		assertThat(JsonPath.<String>read(r, "$.key")).endsWith(".m4a");
	}

	@Test
	void 모르는_형식은_거절한다() throws Exception {
		String id = pushDream(this.token, 60_000, null);
		ResultActions r = uploadAs(this.token, id, "mp3").andExpect(status().isBadRequest());
		assertThat(JsonPath.<String>read(json(r), "$.code")).isEqualTo("unsupported_format");
	}

	@Test
	void 다_올렸다고_알리면_audioUrl이_채워지고_글과_기기_시각은_그대로다() throws Exception {
		String id = pushDream(this.token, 60_000, null);
		Dream before = this.dreams.findById(id).orElseThrow();

		String key = JsonPath.read(json(upload(this.token, id)), "$.key");
		this.storage.put(key, 1_000_000);
		String r = json(complete(this.token, id, key).andExpect(status().isOk()));
		assertThat(JsonPath.<String>read(r, "$.sttStatus")).isEqualTo("pending");

		Dream after = this.dreams.findById(id).orElseThrow();
		assertThat(after.getAudioUrl()).isEqualTo("s3://fake-bucket/" + key);
		// 서버가 쓰는 것은 audio_url · stt_status · updated_at 뿐이다
		assertThat(after.getText()).isEqualTo(before.getText());
		assertThat(after.getClientUpdatedAt()).isEqualTo(before.getClientUpdatedAt());
		// updated_at 이 올라가야 받기에 다시 내려가 앱이 audioUrl 을 안다
		assertThat(after.getUpdatedAt()).isAfter(before.getUpdatedAt());

		String pulled = json(this.mockMvc.perform(get("/api/sync/dreams").header("Authorization", "Bearer " + this.token)));
		assertThat(JsonPath.<List<String>>read(pulled, "$.dreams[?(@.id=='" + id + "')].audioUrl")).containsExactly(after.getAudioUrl());

		String s = json(stt(this.token, id).andExpect(status().isOk()));
		assertThat(JsonPath.<String>read(s, "$.status")).isEqualTo("pending");
		assertThat(JsonPath.<Integer>read(s, "$.attempts")).isZero();
		assertThat(JsonPath.<Object>read(s, "$.text")).isNull();
	}

	@Test
	void 같은_complete를_두_번_보내도_작업은_하나다() throws Exception {
		String id = pushDream(this.token, 60_000, null);
		String key = JsonPath.read(json(upload(this.token, id)), "$.key");
		this.storage.put(key, 1_000_000);

		complete(this.token, id, key).andExpect(status().isOk());
		// 응답이 유실돼 앱이 다시 보낸 상황
		String again = json(complete(this.token, id, key).andExpect(status().isOk()));
		assertThat(JsonPath.<String>read(again, "$.sttStatus")).isEqualTo("pending");
		assertThat(this.jobs.findAll().stream().filter(j -> j.getDreamId().equals(id)).count()).isEqualTo(1);
	}

	@Test
	void 변환이_끝나면_원문은_stt에만_있고_기록의_글은_그대로다() throws Exception {
		String id = pushDream(this.token, 60_000, null);
		uploadAndComplete(id);
		Dream beforeRun = this.dreams.findById(id).orElseThrow();

		this.transcriber.willReturn("고래가 하늘을 날았다");
		assertThat(this.worker.runOnce()).isTrue();

		String s = json(stt(this.token, id).andExpect(status().isOk()));
		assertThat(JsonPath.<String>read(s, "$.status")).isEqualTo("done");
		assertThat(JsonPath.<String>read(s, "$.text")).isEqualTo("고래가 하늘을 날았다");
		assertThat(JsonPath.<Integer>read(s, "$.attempts")).isEqualTo(1);

		Dream after = this.dreams.findById(id).orElseThrow();
		// 합치기는 앱이 한다. 서버가 text 를 쓰면 사용자 수정과 부딪힌다(039 C1)
		assertThat(after.getText()).isEqualTo("사용자가 적은 글");
		assertThat(after.getClientUpdatedAt()).isEqualTo(beforeRun.getClientUpdatedAt());
		assertThat(after.getUpdatedAt()).isAfter(beforeRun.getUpdatedAt());

		assertThat(this.worker.runOnce()).isFalse();
	}

	@Test
	void 변환_도중_사용자가_고친_글은_그대로_올라간다() throws Exception {
		String id = pushDream(this.token, 60_000, null);
		uploadAndComplete(id);
		this.transcriber.willReturn("변환 원문");
		this.worker.runOnce();

		// 변환이 끝난 뒤 늦게 도착한, 기기에서 더 나중에 고친 글
		String body = """
				{"dreams":[{"id":"%s","recordedAt":"2026-09-17T01:00:00.000Z","title":"고래 꿈","text":"낮에 고친 글",
				"durationMs":60000,"updatedAt":"2026-09-17T01:10:00.000Z"}]}""".formatted(id);
		String r = json(this.mockMvc.perform(post("/api/sync/dreams").header("Authorization", "Bearer " + this.token)
			.contentType(MediaType.APPLICATION_JSON).content(body)));

		// 서버가 client_updated_at 을 올려 두지 않았으므로 skipped 가 되지 않는다
		assertThat(JsonPath.<String>read(r, "$.results[0].status")).isEqualTo("saved");
		assertThat(this.dreams.findById(id).orElseThrow().getText()).isEqualTo("낮에 고친 글");
		assertThat(JsonPath.<String>read(json(stt(this.token, id)), "$.text")).isEqualTo("변환 원문");
	}

	@Test
	void 다시_해볼_만한_실패는_세_번까지_하고_failed가_된다() throws Exception {
		String id = pushDream(this.token, 60_000, null);
		uploadAndComplete(id);
		int max = this.sttProperties.maxAttempts();

		for (int i = 1; i < max; i++) {
			this.transcriber.willFail("provider_error", true);
			this.worker.runOnce();
			// 자동 재시도 중에는 앱에 pending 이고 오류를 보여 주지 않는다
			String s = json(stt(this.token, id));
			assertThat(JsonPath.<String>read(s, "$.status")).isEqualTo("pending");
			assertThat(JsonPath.<Object>read(s, "$.error")).isNull();
		}
		this.transcriber.willFail("provider_error", true);
		this.worker.runOnce();

		String s = json(stt(this.token, id));
		assertThat(JsonPath.<String>read(s, "$.status")).isEqualTo("failed");
		assertThat(JsonPath.<String>read(s, "$.error")).isEqualTo("provider_error");
		assertThat(JsonPath.<Integer>read(s, "$.attempts")).isEqualTo(max);
	}

	@Test
	void 다시_해도_소용없는_실패는_곧바로_failed다() throws Exception {
		String id = pushDream(this.token, 60_000, null);
		uploadAndComplete(id);

		this.transcriber.willFail("no_speech", false);
		this.worker.runOnce();

		String s = json(stt(this.token, id));
		assertThat(JsonPath.<String>read(s, "$.status")).isEqualTo("failed");
		assertThat(JsonPath.<String>read(s, "$.error")).isEqualTo("no_speech");
		assertThat(JsonPath.<Integer>read(s, "$.attempts")).isEqualTo(1);
	}

	@Test
	void 실패한_변환을_다시_하면_처음부터_센다() throws Exception {
		String id = pushDream(this.token, 60_000, null);
		uploadAndComplete(id);
		this.transcriber.willFail("no_speech", false);
		this.worker.runOnce();

		String r = json(retry(this.token, id).andExpect(status().isOk()));
		assertThat(JsonPath.<String>read(r, "$.sttStatus")).isEqualTo("pending");
		assertThat(JsonPath.<Integer>read(json(stt(this.token, id)), "$.attempts")).isZero();

		this.transcriber.willReturn("두 번째에 됐다");
		this.worker.runOnce();
		assertThat(JsonPath.<String>read(json(stt(this.token, id)), "$.status")).isEqualTo("done");
	}

	@Test
	void 대기_중에_다시_하기를_눌러도_아무_일도_없다() throws Exception {
		String id = pushDream(this.token, 60_000, null);
		uploadAndComplete(id);

		String r = json(retry(this.token, id).andExpect(status().isOk()));
		assertThat(JsonPath.<String>read(r, "$.sttStatus")).isEqualTo("pending");
	}

	@Test
	void 변환기가_없으면_작업을_받아_두기만_한다() throws Exception {
		String id = pushDream(this.token, 60_000, null);
		uploadAndComplete(id);

		// 변환 서비스를 아직 고르지 않은 운영 서버와 같은 상태
		SttWorker noTranscriber = new SttWorker(this.jobs, this.dreams, this.transactions,
				new DefaultListableBeanFactory().getBeanProvider(SttTranscriber.class), this.sttProperties);

		assertThat(noTranscriber.runOnce()).isFalse();
		assertThat(this.jobs.findByDreamIdAndType(id, JobType.STT).orElseThrow().getStatus()).isEqualTo(JobStatus.QUEUED);
		assertThat(JsonPath.<String>read(json(stt(this.token, id)), "$.status")).isEqualTo("pending");
	}

	// ---------------------------------------------------------------- 오류

	@Test
	void 토큰이_없으면_401이다() throws Exception {
		this.mockMvc.perform(post("/api/dreams/x/audio/upload")).andExpect(status().isUnauthorized());
		this.mockMvc.perform(get("/api/dreams/x/stt")).andExpect(status().isUnauthorized());
	}

	@Test
	void 동기화_전이거나_남의_기록이면_없는_것으로_답한다() throws Exception {
		ResultActions notSynced = upload(this.token, "not-synced-yet").andExpect(status().isNotFound());
		assertThat(JsonPath.<String>read(json(notSynced), "$.code")).isEqualTo("dream_not_found");

		String mine = pushDream(this.token, 60_000, null);
		String key = uploadAndComplete(mine);

		String stranger = newAccount();
		for (ResultActions r : List.of(upload(stranger, mine), complete(stranger, mine, key), stt(stranger, mine),
				retry(stranger, mine))) {
			r.andExpect(status().isNotFound());
			assertThat(JsonPath.<String>read(json(r), "$.code")).isEqualTo("dream_not_found");
		}
	}

	@Test
	void 끝나지_않은_녹음은_받지_않는다() throws Exception {
		String id = pushDream(this.token, null, null);
		ResultActions r = upload(this.token, id).andExpect(status().isConflict());
		assertThat(JsonPath.<String>read(json(r), "$.code")).isEqualTo("recording_unfinished");
	}

	@Test
	void 지운_기록은_받지_않는다() throws Exception {
		String id = pushDream(this.token, 60_000, Instant.parse("2026-09-17T02:00:00Z"));
		ResultActions r = upload(this.token, id).andExpect(status().isConflict());
		assertThat(JsonPath.<String>read(json(r), "$.code")).isEqualTo("dream_deleted");
	}

	/** 변환기에 답을 넣어 두지 않았으므로, 잘못 불리면 FakeTranscriber 가 AssertionError 로 테스트를 깨뜨린다 */
	@Test
	void 올린_뒤_지운_기록의_작업은_잡지_않는다() throws Exception {
		String id = pushDream(this.token, 60_000, null);
		uploadAndComplete(id);
		pushDeletedAt(this.token, id, Instant.parse("2026-09-17T02:00:00Z"), "2026-09-17T03:00:00.000Z");

		assertThat(this.worker.runOnce()).isFalse();

		// 작업은 줄에 그대로다 — 되살리면 그때 잡히도록. 기록도 pending 그대로다
		assertThat(this.jobs.findByDreamIdAndType(id, JobType.STT).orElseThrow().getStatus()).isEqualTo(JobStatus.QUEUED);
		String r = json(stt(this.token, id));
		assertThat(JsonPath.<String>read(r, "$.status")).isEqualTo("pending");
		assertThat(JsonPath.<Integer>read(r, "$.attempts")).isZero();
	}

	@Test
	void 되살리면_남아_있던_작업이_변환된다() throws Exception {
		String id = pushDream(this.token, 60_000, null);
		uploadAndComplete(id);
		pushDeletedAt(this.token, id, Instant.parse("2026-09-17T02:00:00Z"), "2026-09-17T03:00:00.000Z");
		assertThat(this.worker.runOnce()).isFalse();

		pushDeletedAt(this.token, id, null, "2026-09-17T04:00:00.000Z");
		this.transcriber.willReturn("되살린 뒤 변환");
		assertThat(this.worker.runOnce()).isTrue();

		String r = json(stt(this.token, id));
		assertThat(JsonPath.<String>read(r, "$.status")).isEqualTo("done");
		assertThat(JsonPath.<String>read(r, "$.text")).isEqualTo("되살린 뒤 변환");
	}

	@Test
	void 지운_기록은_다시_하기도_거절한다() throws Exception {
		String id = pushDream(this.token, 60_000, null);
		uploadAndComplete(id);
		pushDeletedAt(this.token, id, Instant.parse("2026-09-17T02:00:00Z"), "2026-09-17T03:00:00.000Z");

		ResultActions r = retry(this.token, id).andExpect(status().isConflict());
		assertThat(JsonPath.<String>read(json(r), "$.code")).isEqualTo("dream_deleted");
	}

	@Test
	void 이미_올라간_기록에_다시_자리를_달라면_거절한다() throws Exception {
		String id = pushDream(this.token, 60_000, null);
		uploadAndComplete(id);
		ResultActions r = upload(this.token, id).andExpect(status().isConflict());
		assertThat(JsonPath.<String>read(json(r), "$.code")).isEqualTo("audio_exists");
	}

	@Test
	void 이미_끝난_기록에_다른_파일로_complete하면_거절한다() throws Exception {
		String id = pushDream(this.token, 60_000, null);
		String first = JsonPath.read(json(upload(this.token, id)), "$.key");
		String second = JsonPath.read(json(upload(this.token, id)), "$.key");
		this.storage.put(first, 1_000);
		this.storage.put(second, 1_000);
		complete(this.token, id, first).andExpect(status().isOk());

		ResultActions r = complete(this.token, id, second).andExpect(status().isConflict());
		assertThat(JsonPath.<String>read(json(r), "$.code")).isEqualTo("audio_exists");
	}

	@Test
	void 다른_기록의_키로는_complete할_수_없다() throws Exception {
		String a = pushDream(this.token, 60_000, null);
		String b = pushDream(this.token, 60_000, null);
		String keyOfA = JsonPath.read(json(upload(this.token, a)), "$.key");
		this.storage.put(keyOfA, 1_000);

		for (String bad : List.of(keyOfA, "audio/../other.m4a", "")) {
			ResultActions r = complete(this.token, b, bad).andExpect(status().isBadRequest());
			assertThat(JsonPath.<String>read(json(r), "$.code")).isEqualTo("key_mismatch");
		}
		assertThat(this.dreams.findById(b).orElseThrow().getAudioUrl()).isNull();
	}

	@Test
	void 올리지_않고_complete하면_다시_올리라고_한다() throws Exception {
		String id = pushDream(this.token, 60_000, null);
		String key = JsonPath.read(json(upload(this.token, id)), "$.key");

		ResultActions r = complete(this.token, id, key).andExpect(status().isUnprocessableContent());
		assertThat(JsonPath.<String>read(json(r), "$.code")).isEqualTo("upload_missing");
		assertThat(this.dreams.findById(id).orElseThrow().getAudioUrl()).isNull();
	}

	@Test
	void 너무_큰_파일은_지우고_거절한다() throws Exception {
		String id = pushDream(this.token, 60_000, null);
		String key = JsonPath.read(json(upload(this.token, id)), "$.key");
		this.storage.put(key, 26_214_401);

		ResultActions r = complete(this.token, id, key).andExpect(status().isContentTooLarge());
		assertThat(JsonPath.<String>read(json(r), "$.code")).isEqualTo("audio_too_large");
		assertThat(this.storage.wasDeleted(key)).isTrue();
		assertThat(this.dreams.findById(id).orElseThrow().getAudioUrl()).isNull();
	}

	@Test
	void 오디오가_없는_기록의_변환_상태는_없다() throws Exception {
		String id = pushDream(this.token, 60_000, null);
		for (ResultActions r : List.of(stt(this.token, id), retry(this.token, id))) {
			r.andExpect(status().isNotFound());
			assertThat(JsonPath.<String>read(json(r), "$.code")).isEqualTo("no_audio");
		}
	}

	@Test
	void 끝난_변환은_다시_하지_않는다() throws Exception {
		String id = pushDream(this.token, 60_000, null);
		uploadAndComplete(id);
		this.transcriber.willReturn("끝");
		this.worker.runOnce();

		ResultActions r = retry(this.token, id).andExpect(status().isConflict());
		assertThat(JsonPath.<String>read(json(r), "$.code")).isEqualTo("already_done");
	}

	// ---------------------------------------------------------------- 문서 105 R3 업로드 상한

	private ResultActions uploadSized(String id, long bytes) throws Exception {
		return this.mockMvc.perform(post("/api/dreams/" + id + "/audio/upload").header("Authorization", "Bearer " + this.token)
			.contentType(MediaType.APPLICATION_JSON).content("{\"format\":\"wav\",\"bytes\":" + bytes + "}"));
	}

	@Test
	void 크기를_알리면_그_크기로_서명하고_상한을_넘으면_413_이다() throws Exception {
		String id = pushDream(this.token, 60_000, null);
		uploadSized(id, 1_234_567).andExpect(status().isOk());
		assertThat(this.storage.lastContentLength).isEqualTo(1_234_567L);

		uploadSized(id, 26_214_401).andExpect(status().isContentTooLarge())
			.andExpect(jsonPath("$.code").value("audio_too_large"));
		uploadSized(id, 0).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("invalid_size"));
	}

	/** 앱이 OTA c8474017 부터 크기를 보내 필수로 바꿨다. 크기 없이는 큰 파일을 얼마든지 올려 둘 수 있다 */
	@Test
	void 크기를_보내지_않으면_400_invalid_size_다() throws Exception {
		String id = pushDream(this.token, 60_000, null);
		this.mockMvc.perform(post("/api/dreams/" + id + "/audio/upload").header("Authorization", "Bearer " + this.token))
			.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("invalid_size"));
		this.mockMvc.perform(post("/api/dreams/" + id + "/audio/upload").header("Authorization", "Bearer " + this.token)
			.contentType(MediaType.APPLICATION_JSON).content("{\"format\":\"wav\"}"))
			.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("invalid_size"));
	}

	@Test
	void 올리다_만_파일이_셋이면_더_주지_않는다() throws Exception {
		String id = pushDream(this.token, 60_000, null);
		for (int i = 0; i < AudioService.MAX_PENDING_UPLOADS; i++) {
			String key = JsonPath.read(json(upload(this.token, id).andExpect(status().isOk())), "$.key");
			this.storage.put(key, 1000);
		}
		upload(this.token, id).andExpect(status().isTooManyRequests()).andExpect(jsonPath("$.code").value("too_many_uploads"));
	}

	@Test
	void 하루_지난_붙지_않은_파일만_정리한다() throws Exception {
		String id = pushDream(this.token, 60_000, null);
		Instant old = Instant.now().minus(AudioSweeper.ORPHAN_AGE).minusSeconds(60);
		String orphan = JsonPath.read(json(upload(this.token, id).andExpect(status().isOk())), "$.key");
		this.storage.put(orphan, 1000, old);
		String fresh = JsonPath.read(json(upload(this.token, id).andExpect(status().isOk())), "$.key");
		this.storage.put(fresh, 1000);
		String attached = JsonPath.read(json(upload(this.token, id).andExpect(status().isOk())), "$.key");
		this.storage.put(attached, 1000, old);
		complete(this.token, id, attached).andExpect(status().isOk());

		this.sweeper.sweep(Instant.now());

		assertThat(this.storage.has(orphan)).isFalse();
		assertThat(this.storage.has(fresh)).isTrue();
		assertThat(this.storage.has(attached)).isTrue();
	}

	// ---------------------------------------------------------------- 내려받기(문서 117 S4b)

	private ResultActions download(String token, String id) throws Exception {
		return this.mockMvc.perform(get("/api/dreams/" + id + "/audio").header("Authorization", "Bearer " + token));
	}

	@Test
	void 내려받기는_이_기록의_파일을_서명하고_형식과_크기를_준다() throws Exception {
		String id = pushDream(this.token, 60_000, null);
		String key = uploadAndComplete(id);

		String r = json(download(this.token, id).andExpect(status().isOk()));
		assertThat(JsonPath.<String>read(r, "$.downloadUrl")).contains(key).contains("fake-get");
		assertThat(JsonPath.<String>read(r, "$.format")).isEqualTo("m4a");
		assertThat(JsonPath.<Integer>read(r, "$.bytes")).isEqualTo(1_000_000);
		assertThat(JsonPath.<String>read(r, "$.expiresAt")).isNotBlank();
	}

	@Test
	void 받아쓰기_녹음은_wav로_알려_준다() throws Exception {
		String id = pushDream(this.token, 60_000, null);
		String key = JsonPath.read(json(uploadAs(this.token, id, "wav").andExpect(status().isOk())), "$.key");
		this.storage.put(key, 2_000);
		complete(this.token, id, key).andExpect(status().isOk());

		String r = json(download(this.token, id).andExpect(status().isOk()));
		assertThat(JsonPath.<String>read(r, "$.format")).isEqualTo("wav");
		assertThat(JsonPath.<Integer>read(r, "$.bytes")).isEqualTo(2_000);
	}

	@Test
	void 녹음이_올라가지_않은_기록은_no_audio다() throws Exception {
		String id = pushDream(this.token, 60_000, null);
		ResultActions r = download(this.token, id).andExpect(status().isNotFound());
		assertThat(JsonPath.<String>read(json(r), "$.code")).isEqualTo("no_audio");
	}

	/** 남의 기록 · 없는 기록은 같은 답이다 — 다른 사람의 기록 id 가 있는지 떠볼 수 없게 */
	@Test
	void 남의_기록과_없는_기록은_똑같이_dream_not_found다() throws Exception {
		String id = pushDream(this.token, 60_000, null);
		uploadAndComplete(id);
		String other = newAccount();

		ResultActions theirs = download(other, id).andExpect(status().isNotFound());
		assertThat(JsonPath.<String>read(json(theirs), "$.code")).isEqualTo("dream_not_found");
		ResultActions missing = download(this.token, newId()).andExpect(status().isNotFound());
		assertThat(JsonPath.<String>read(json(missing), "$.code")).isEqualTo("dream_not_found");
	}

	@Test
	void 지운_기록은_dream_deleted다() throws Exception {
		String id = pushDream(this.token, 60_000, null);
		uploadAndComplete(id);
		pushDeletedAt(this.token, id, Instant.parse("2026-09-18T00:00:00Z"), "2026-09-18T00:00:00.000Z");

		ResultActions r = download(this.token, id).andExpect(status().isConflict());
		assertThat(JsonPath.<String>read(json(r), "$.code")).isEqualTo("dream_deleted");
	}

	/** 기록에는 적혀 있는데 파일이 없으면 서명하지 않는다 — 서명만 주면 앱은 S3 의 403 을 받아 까닭을 모른다 */
	@Test
	void 파일이_없어졌으면_audio_missing이다() throws Exception {
		String id = pushDream(this.token, 60_000, null);
		String key = uploadAndComplete(id);
		this.storage.delete(key);

		ResultActions r = download(this.token, id).andExpect(status().isNotFound());
		assertThat(JsonPath.<String>read(json(r), "$.code")).isEqualTo("audio_missing");
	}

	/** S3 가 잠깐 안 되면 500 이 아니라 503 — 앱이 다시 해 볼 수 있다 */
	@Test
	void 저장소가_안_되면_503_audio_unavailable이다() throws Exception {
		String id = pushDream(this.token, 60_000, null);
		uploadAndComplete(id);
		this.storage.failReads(true);
		try {
			ResultActions r = download(this.token, id).andExpect(status().isServiceUnavailable());
			assertThat(JsonPath.<String>read(json(r), "$.code")).isEqualTo("audio_unavailable");
		}
		finally {
			this.storage.failReads(false);
		}
	}

	/** complete 가 받는 키 모양(UUID.m4a|wav)이 아니면 서명하지 않는다 — 확장자도 믿을 수 없다 */
	@Test
	void 키_모양이_다르면_서명하지_않는다() throws Exception {
		String id = pushDream(this.token, 60_000, null);
		Dream dream = this.dreams.findById(id).orElseThrow();
		String odd = AudioService.prefix(dream.getUserId(), id) + "odd.mp3";
		this.storage.put(odd, 1_000);
		this.transactions.executeWithoutResult(s -> {
			Dream d = this.dreams.findById(id).orElseThrow();
			d.attachAudio(this.storage.location(odd), Instant.now());
			this.dreams.save(d);
		});

		ResultActions r = download(this.token, id).andExpect(status().isNotFound());
		assertThat(JsonPath.<String>read(json(r), "$.code")).isEqualTo("audio_missing");
	}

	@Test
	void 내려받기도_토큰이_없으면_401이다() throws Exception {
		this.mockMvc.perform(get("/api/dreams/" + newId() + "/audio")).andExpect(status().isUnauthorized());
	}
}
