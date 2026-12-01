package com.kkume.server.comic;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.kkume.server.TestcontainersConfiguration;
import com.kkume.server.auth.GoogleTokenVerifier;
import com.kkume.server.auth.SocialIdentity;
import com.kkume.server.user.AccountDeletionService;
import com.kkume.server.user.Provider;

/**
 * 꿈 만화를 만들기 부탁부터 그림까지 돌린다. 계약은 문서 081(01 · 02 · 03 · 04장), 모델 · 상한은 06장.
 *
 * <p>모델은 가짜({@link FakeComicAi})고, 일꾼은 테스트가 직접 {@link ComicWorker#runOnce()}로 돌린다.
 * 다른 테스트가 줄에 남긴 만화가 없게 매번 줄을 비운다.
 */
@Import({ TestcontainersConfiguration.class, ComicApiTest.Fakes.class })
@SpringBootTest(properties = { "kkume.stt.worker-enabled=false", "kkume.comic.worker-enabled=false",
		"kkume.comic.bucket=test-bucket", "kkume.comic.service-daily-neurons=1000000" })
@AutoConfigureMockMvc
class ComicApiTest {

	@TestConfiguration(proxyBeanMethods = false)
	static class Fakes {

		@Bean
		@Primary
		FakeComicStorage fakeComicStorage() {
			return new FakeComicStorage();
		}

		@Bean
		@Primary
		FakeComicAi fakeComicAi() {
			return new FakeComicAi();
		}
	}

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private ComicWorker worker;

	@Autowired
	private FakeComicAi ai;

	@Autowired
	private FakeComicStorage storage;

	@Autowired
	private AccountDeletionService deletion;

	@MockitoBean
	private GoogleTokenVerifier googleVerifier;

	private record Who(String id, String token) {
	}

	private Who me;

	@BeforeEach
	void setUp() throws Exception {
		drain();
		this.ai.reset();
		this.me = login();
	}

	@AfterEach
	void tearDown() {
		drain();
		this.ai.reset();
		// 서비스 전체를 막는 행(무료 한도 초과)이 다음 테스트에 남지 않게
		this.jdbc.update("update comics set fail_code = 'budget_test' where fail_code = 'budget'");
	}

	// ---------------------------------------------------------------- 도우미

	private void drain() {
		while (this.worker.runOnce()) {
			// 줄이 빌 때까지
		}
	}

	private Who login() throws Exception {
		given(this.googleVerifier.verify(anyString()))
			.willReturn(new SocialIdentity(Provider.GOOGLE, "google-sub-" + UUID.randomUUID()));
		String r = this.mockMvc
			.perform(post("/api/auth/google").contentType(MediaType.APPLICATION_JSON)
				.content("{\"idToken\":\"x\",\"consentVersion\":\"2026-10-07\"}"))
			.andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
		return new Who(JsonPath.read(r, "$.user.id"), JsonPath.read(r, "$.accessToken"));
	}

	private ResultActions call(Who who, MockHttpServletRequestBuilder req) throws Exception {
		return this.mockMvc.perform(who == null ? req : req.header("Authorization", "Bearer " + who.token()));
	}

	private ResultActions create(Who who, String dreamId, String text, String style) throws Exception {
		return call(who, post("/api/comics").contentType(MediaType.APPLICATION_JSON).content("""
				{"dreamId":"%s","title":"복도 꿈","dreamText":"%s","style":"%s"}""".formatted(dreamId, text, style)));
	}

	private String createId(Who who, String dreamId) throws Exception {
		return createId(who, dreamId, "soft");
	}

	private String createId(Who who, String dreamId, String style) throws Exception {
		return JsonPath.read(json(create(who, dreamId, "학교 복도가 끝없이 길어졌다.", style).andExpect(status().isAccepted())),
				"$.id");
	}

	private static String json(ResultActions r) throws Exception {
		return r.andReturn().getResponse().getContentAsString();
	}

	private String read(Who who, String comicId) throws Exception {
		return json(call(who, get("/api/comics/" + comicId)).andExpect(status().isOk()));
	}

	private static String dreamId() {
		return "d-" + UUID.randomUUID().toString().substring(0, 12);
	}

	// ---------------------------------------------------------------- 01 · 02 만들기 · 읽기

	@Test
	void 만들면_queued_로_받고_일꾼이_대본과_그림을_만들어_done_이_된다() throws Exception {
		String dream = dreamId();
		create(this.me, dream, "학교 복도가 끝없이 길어졌다.", "soft")
			.andExpect(status().isAccepted())
			.andExpect(jsonPath("$.status").value("queued"))
			.andExpect(jsonPath("$.dreamId").value(dream))
			.andExpect(jsonPath("$.style").value("soft"))
			.andExpect(jsonPath("$.layout").doesNotExist())
			.andExpect(jsonPath("$.imageUrls").isEmpty())
			.andExpect(jsonPath("$.panels").isEmpty())
			.andExpect(jsonPath("$.finishedAt").doesNotExist());

		drain();

		String id = JsonPath.read(json(call(this.me, get("/api/comics").param("dreamId", dream))), "$.items[0].id");
		String r = read(this.me, id);
		assertThat((String) JsonPath.read(r, "$.status")).isEqualTo("done");
		assertThat((String) JsonPath.read(r, "$.layout")).isEqualTo("grid2x2");
		List<String> urls = JsonPath.read(r, "$.imageUrls");
		assertThat(urls).singleElement().asString().contains("comics/" + this.me.id() + "/" + id + "/grid.jpg");
		List<Map<String, Object>> panels = JsonPath.read(r, "$.panels");
		assertThat(panels).hasSize(4);
		assertThat(panels.get(0)).containsEntry("caption", "복도를 걸었는데 길이 끝없이 늘어났다").containsEntry("dialogue", null);
		assertThat(panels.get(1)).containsEntry("dialogue", "바다다!");
		// 모델이 "null" 이라는 글자를 쓰면 없음으로 본다
		assertThat(panels.get(2)).containsEntry("dialogue", null);
		assertThat((String) JsonPath.read(r, "$.finishedAt")).isNotNull();
		assertThat((Object) JsonPath.read(r, "$.failMessage")).isNull();

		// 꿈 제목 · 본문만 모델에 간다. 그림 프롬프트에는 글자를 넣지 말라는 말과 그림체가 들어간다
		assertThat(this.ai.lastUserMessage).isEqualTo("복도 꿈\n\n학교 복도가 끝없이 길어졌다.");
		// 그림은 D 방식(문서 100 2장): 인물을 줄 세운 기준 그림 한 장 → 컷 넷을 따로, 그 컷 인물의 조각만 참조로
		assertThat(this.ai.sizes).containsExactly("1024x512", "512x512", "512x512", "512x512", "512x512");
		assertThat(this.ai.prompts.get(0)).contains("Character reference sheet",
				"1. a young adult with short black hair wearing a grey hoodie; 2. a small white puppy with a red collar", "pastel watercolor");
		// 4컷은 who 에 PUPPY 만 적었지만 장면에 ME 가 나와 둘 다 넣는다(인물 순서)
		assertThat(this.ai.referenceCounts).containsExactly(0, 1, 1, 0, 2);
		assertThat(this.ai.prompts.get(1)).contains("no text", "pastel watercolor", "not split into smaller panels",
				"image 1 is ME (a young adult with short black hair wearing a grey hoodie)",
				"Scene: In a long school hallway, ME walks as the hallway stretches endlessly.");
		assertThat(this.ai.prompts.get(3)).contains("No people or animals in this panel.");
		assertThat(this.ai.prompts.get(4)).contains("image 1 is ME (", "image 2 is PUPPY (a small white puppy with a red collar)");
		// 붙인 그림은 1024×1024 한 장 — 앱은 지금처럼 네 칸으로 잘라 본다
		java.awt.image.BufferedImage grid = javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(
				this.storage.get("comics/" + this.me.id() + "/" + id + "/grid.jpg")));
		assertThat(grid.getWidth()).isEqualTo(1024);
		assertThat(grid.getHeight()).isEqualTo(1024);

		// 끝난 만화에는 꿈 내용 · 장면 묘사가 남지 않는다
		Map<String, Object> row = this.jdbc.queryForMap("select title, dream_text, scenes from comics where id = ?::uuid", id);
		assertThat(row.values()).containsOnlyNulls();
	}

	@Test
	void 호출마다_원가를_뉴런과_환산_금액으로_남긴다() throws Exception {
		String id = createId(this.me, dreamId());
		drain();

		List<Map<String, Object>> costs = this.jdbc.queryForList(
				"select step, model, ok, input_tokens, output_tokens, images, neurons, usd from comic_costs where comic_id = ?::uuid order by id",
				id);
		assertThat(costs).hasSize(6);
		assertThat(costs.get(0)).containsEntry("step", "script").containsEntry("model", "@cf/openai/gpt-oss-120b")
			.containsEntry("ok", true).containsEntry("input_tokens", 600).containsEntry("output_tokens", 900);
		// 600 × $0.35/M + 900 × $0.75/M = $0.000885 = 80.455 뉴런
		assertThat((BigDecimal) costs.get(0).get("usd")).isEqualByComparingTo("0.000885");
		assertThat((BigDecimal) costs.get(0).get("neurons")).isEqualByComparingTo("80.455");
		// 그림은 크기와 상관없이 한 번에 104.20뉴런(10-27 실측) — 기준 그림은 참조 없음
		assertThat(costs.get(1)).containsEntry("step", "image").containsEntry("images", 1);
		assertThat((BigDecimal) costs.get(1).get("usd")).isEqualByComparingTo("0.001146");
		assertThat((BigDecimal) costs.get(1).get("neurons")).isEqualByComparingTo("104.200");
		// 참조 그림 한 장에 5.37뉴런이 붙는다
		assertThat((BigDecimal) costs.get(2).get("neurons")).isEqualByComparingTo("109.570");
		assertThat(costs.subList(1, 6)).extracting(m -> m.get("step")).containsOnly("image");
	}

	@Test
	void 잉크_그림체는_흑백_만화_프롬프트로_그린다() throws Exception {
		create(this.me, dreamId(), "시험 날 펜이 없었다.", "ink").andExpect(status().isAccepted());
		drain();
		assertThat(this.ai.lastPrompt).contains("black and white ink manga style").doesNotContain("watercolor");
	}

	/** 색칠한 그림을 주는 모델 — 흑백 펜이면 서버가 회색조로 바꾸는지 본다(이슈 #207) */
	private static byte[] colored() {
		try {
			java.awt.image.BufferedImage image = new java.awt.image.BufferedImage(64, 64, java.awt.image.BufferedImage.TYPE_INT_RGB);
			java.awt.Graphics2D g = image.createGraphics();
			g.setColor(new java.awt.Color(230, 40, 40));
			g.fillRect(0, 0, 64, 64);
			g.dispose();
			java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
			javax.imageio.ImageIO.write(image, "jpeg", out);
			return out.toByteArray();
		}
		catch (java.io.IOException ex) {
			throw new java.io.UncheckedIOException(ex);
		}
	}

	/** 가운데 픽셀의 채도(최대 채널 - 최소 채널) */
	private static int chroma(byte[] jpeg) throws Exception {
		java.awt.image.BufferedImage image = javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(jpeg));
		java.awt.Color c = new java.awt.Color(image.getRGB(image.getWidth() / 2, image.getHeight() / 2));
		return Math.max(c.getRed(), Math.max(c.getGreen(), c.getBlue())) - Math.min(c.getRed(), Math.min(c.getGreen(), c.getBlue()));
	}

	@Test
	void 흑백_펜은_참조와_붙인_그림을_회색조로_바꾸고_프롬프트_끝에서_색을_막는다() throws Exception {
		this.ai.references.clear();
		for (int i = 0; i < 5; i++) {
			this.ai.nextImage(ComicApiTest::colored);
		}
		String id = createId(this.me, dreamId(), "ink");
		drain();

		assertThat(this.ai.prompts.get(1)).endsWith(ComicScript.INK_ONLY);
		assertThat(this.ai.lastPrompt).endsWith(ComicScript.INK_ONLY);
		// 컷에 넣은 기준 그림 조각도 회색조 — 컬러 참조를 주면 컷이 색을 옮겨 온다
		assertThat(this.ai.references).isNotEmpty();
		for (byte[] ref : this.ai.references) {
			assertThat(chroma(ref)).isLessThan(8);
		}
		assertThat(chroma(this.storage.get("comics/" + this.me.id() + "/" + id + "/grid.jpg"))).isLessThan(8);
	}

	@Test
	void 수채는_색을_그대로_두고_흑백_지시를_붙이지_않는다() throws Exception {
		for (int i = 0; i < 5; i++) {
			this.ai.nextImage(ComicApiTest::colored);
		}
		String id = createId(this.me, dreamId(), "soft");
		drain();

		assertThat(this.ai.lastPrompt).doesNotContain(ComicScript.INK_ONLY);
		assertThat(chroma(this.storage.get("comics/" + this.me.id() + "/" + id + "/grid.jpg"))).isGreaterThan(100);
	}

	@Test
	void 본문이_비었거나_너무_길거나_모르는_그림체면_400_invalid_comic_input() throws Exception {
		create(this.me, dreamId(), "   ", "soft").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("invalid_comic_input"));
		create(this.me, dreamId(), "꿈", "watercolor").andExpect(status().isBadRequest());
		create(this.me, dreamId(), "가".repeat(20_001), "soft").andExpect(status().isBadRequest());
		create(this.me, "", "꿈", "soft").andExpect(status().isBadRequest());
		call(this.me, post("/api/comics").contentType(MediaType.APPLICATION_JSON).content("{}"))
			.andExpect(status().isBadRequest());
		// 20,000자는 받는다
		create(this.me, dreamId(), "가".repeat(20_000), "soft").andExpect(status().isAccepted());
	}

	@Test
	void 로그인하지_않으면_401() throws Exception {
		create(null, dreamId(), "꿈", "soft").andExpect(status().isUnauthorized());
		call(null, get("/api/comics").param("dreamId", "x")).andExpect(status().isUnauthorized());
	}

	@Test
	void 남의_만화는_없는_것과_같다() throws Exception {
		String id = createId(this.me, dreamId());
		Who other = login();
		call(other, get("/api/comics/" + id)).andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("comic_not_found"));
		call(other, delete("/api/comics/" + id)).andExpect(status().isNotFound());
		call(this.me, get("/api/comics/not-a-uuid")).andExpect(status().isNotFound());
		call(this.me, get("/api/comics/" + id)).andExpect(status().isOk());
	}

	@Test
	void 꿈별_목록은_내_것만_최신순이고_지운_것은_빠진다() throws Exception {
		String dream = dreamId();
		String first = createId(this.me, dream);
		drain();
		// 최신순이 갈리게 첫 편은 어제 만든 것으로 옮겨 둔다
		this.jdbc.update("update comics set created_at = created_at - interval '1 day' where id = ?::uuid", first);
		String second = createId(this.me, dream);
		drain();
		createId(login(), dream);

		String r = json(call(this.me, get("/api/comics").param("dreamId", dream)).andExpect(status().isOk()));
		assertThat((List<String>) JsonPath.read(r, "$.items[*].id")).containsExactly(second, first);

		call(this.me, delete("/api/comics/" + second)).andExpect(status().isNoContent());
		r = json(call(this.me, get("/api/comics").param("dreamId", dream)));
		assertThat((List<String>) JsonPath.read(r, "$.items[*].id")).containsExactly(first);
		call(this.me, get("/api/comics")).andExpect(status().isBadRequest());
	}

	// ---------------------------------------------------------------- 상한

	@Test
	void 만드는_중이면_409_comic_in_progress_와_그_만화_id() throws Exception {
		String id = createId(this.me, dreamId());
		create(this.me, dreamId(), "다른 꿈", "soft").andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("comic_in_progress"))
			.andExpect(jsonPath("$.comicId").value(id));
	}

	@Test
	void 하루_두_편을_만들면_429_comic_daily_limit_와_KST_자정() throws Exception {
		createId(this.me, dreamId());
		drain();
		createId(this.me, dreamId());
		drain();
		String r = json(create(this.me, dreamId(), "또 다른 꿈", "soft").andExpect(status().isTooManyRequests())
			.andExpect(jsonPath("$.code").value("comic_daily_limit")));
		String resetAt = JsonPath.read(r, "$.resetAt");
		// KST 자정 = 전날 15:00 UTC
		assertThat(resetAt).endsWith("T15:00:00Z");
	}

	@Test
	void 지운_만화도_하루_몫으로_센다() throws Exception {
		for (int i = 0; i < 2; i++) {
			String id = createId(this.me, dreamId());
			drain();
			call(this.me, delete("/api/comics/" + id)).andExpect(status().isNoContent());
		}
		create(this.me, dreamId(), "또 다른 꿈", "soft").andExpect(status().isTooManyRequests());
	}

	/** 그날(UTC) 쓴 뉴런을 몫 - 남길 만큼으로 채운다. 채운 행을 돌려준다 — 끝나면 지운다 */
	private UUID fillNeurons(long leave) {
		BigDecimal spent = this.jdbc.queryForObject(
				"select coalesce(sum(neurons), 0) from comic_costs where created_at >= date_trunc('day', now() at time zone 'utc') at time zone 'utc'",
				BigDecimal.class);
		long inFlight = this.jdbc.queryForObject(
				"select count(*) from comics where status in ('queued', 'scripting', 'drawing') and deleted_at is null", Long.class);
		BigDecimal fill = BigDecimal.valueOf(1_000_000 - leave - 650 * inFlight).subtract(spent);
		UUID marker = UUID.randomUUID();
		this.jdbc.update("""
				insert into comic_costs (comic_id, step, model, ok, images, neurons, usd, duration_ms, created_at)
				values (?, 'image', 'filler', true, 1, ?, 0, 0, now())""", marker, fill);
		return marker;
	}

	@Test
	void 서비스_전체_하루_몫을_넘으면_503_comic_budget_exhausted() throws Exception {
		// 한 편(650)이 들어갈 자리가 649 뿐이다
		UUID filler = fillNeurons(649);
		try {
			create(this.me, dreamId(), "꿈", "soft").andExpect(status().isServiceUnavailable())
				.andExpect(jsonPath("$.code").value("comic_budget_exhausted"));
		}
		finally {
			this.jdbc.update("delete from comic_costs where comic_id = ?", filler);
		}
		create(this.me, dreamId(), "꿈", "soft").andExpect(status().isAccepted());
	}

	@Test
	void 만드는_중인_만화도_몫을_미리_잡는다() throws Exception {
		// 두 편 자리가 있다. 하나를 받아 두면(아직 안 그림) 남은 자리는 한 편 — 다른 사람 하나는 받고 그다음은 막는다
		UUID filler = fillNeurons(1300);
		try {
			createId(this.me, dreamId());
			createId(login(), dreamId());
			create(login(), dreamId(), "꿈", "soft").andExpect(status().isServiceUnavailable())
				.andExpect(jsonPath("$.code").value("comic_budget_exhausted"));
		}
		finally {
			this.jdbc.update("delete from comic_costs where comic_id = ?", filler);
		}
	}

	@Test
	void 탈퇴하고_다시_가입해도_서비스_몫은_되살아나지_않는다() throws Exception {
		// 한 편 자리만 남긴다. 만들고(원가가 남는다) → 탈퇴 → 새 계정은 막혀야 한다(문서 105 R2)
		UUID filler = fillNeurons(650);
		Who quitter = login();
		try {
			createId(quitter, dreamId());
			drain();
			this.deletion.delete(UUID.fromString(quitter.id()));
			assertThat(this.jdbc.queryForObject("select count(*) from comics where user_id = ?::uuid", Long.class, quitter.id()))
				.isZero();
			create(login(), dreamId(), "꿈", "soft").andExpect(status().isServiceUnavailable())
				.andExpect(jsonPath("$.code").value("comic_budget_exhausted"));
		}
		finally {
			this.jdbc.update("delete from comic_costs where comic_id = ?", filler);
		}
	}

	@Test
	void 같은_사람이_동시에_만들어도_하나만_들어가고_나머지는_409() throws Exception {
		int n = 4;
		java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(n);
		java.util.concurrent.CountDownLatch start = new java.util.concurrent.CountDownLatch(1);
		List<java.util.concurrent.Future<Integer>> results = new java.util.ArrayList<>();
		for (int i = 0; i < n; i++) {
			results.add(pool.submit(() -> {
				start.await();
				return create(this.me, dreamId(), "동시에 누른 꿈", "soft").andReturn().getResponse().getStatus();
			}));
		}
		start.countDown();
		List<Integer> codes = new java.util.ArrayList<>();
		for (java.util.concurrent.Future<Integer> f : results) {
			codes.add(f.get(30, java.util.concurrent.TimeUnit.SECONDS));
		}
		pool.shutdown();
		assertThat(codes).containsOnly(202, 409);
		assertThat(codes).filteredOn(c -> c == 202).hasSize(1);
	}

	@Test
	void 만드는_중에_지워_실패로_끝나도_하루_몫으로_센다() throws Exception {
		String id = createId(this.me, dreamId());
		call(this.me, delete("/api/comics/" + id)).andExpect(status().isNoContent());
		// 일꾼이 잡은 뒤 지워져 멈췄다가 lease 가 지나 실패로 끝난 경우
		this.jdbc.update("update comics set status = 'drawing', locked_at = now() - interval '11 minutes' where id = ?::uuid", id);
		this.worker.runOnce();
		assertThat(this.jdbc.queryForObject("select status from comics where id = ?::uuid", String.class, id)).isEqualTo("failed");
		createId(this.me, dreamId());
		drain();
		create(this.me, dreamId(), "또 다른 꿈", "soft").andExpect(status().isTooManyRequests());
	}

	@Test
	void 거절_실패가_이어져도_하루_시도는_다섯_번까지() throws Exception {
		for (int i = 0; i < 5; i++) {
			this.ai.nextImage(() -> {
				throw FakeComicAi.failure(ComicAiException.Kind.REFUSED, "cf_8007");
			});
			createId(this.me, dreamId());
			drain();
		}
		create(this.me, dreamId(), "여섯 번째", "soft").andExpect(status().isTooManyRequests())
			.andExpect(jsonPath("$.code").value("comic_daily_limit"));
	}

	// ---------------------------------------------------------------- 주인공 성별 (088)

	private ResultActions createWithGender(Who who, String genderJson) throws Exception {
		return call(who, post("/api/comics").contentType(MediaType.APPLICATION_JSON).content("""
				{"dreamId":"%s","title":"복도 꿈","dreamText":"학교 복도가 끝없이 길어졌다.","style":"soft"%s}"""
			.formatted(dreamId(), genderJson)));
	}

	private String gender(String id) {
		return this.jdbc.queryForObject("select gender from comics where id = ?::uuid", String.class, id);
	}

	@Test
	void 성별을_보내면_대본_프롬프트_끝에_한_줄이_붙고_대본이_끝나면_비운다() throws Exception {
		String id = JsonPath.read(json(createWithGender(this.me, ",\"gender\":\"female\"").andExpect(status().isAccepted())), "$.id");
		assertThat(gender(id)).isEqualTo("female");
		drain();
		assertThat(this.ai.lastSystem).startsWith(ComicScript.SYSTEM).endsWith(
				"\nThe dreamer ME is a woman: the look of ME must describe a woman.");
		assertThat((String) JsonPath.read(read(this.me, id), "$.status")).isEqualTo("done");
		assertThat(gender(id)).isNull();

		String man = JsonPath.read(json(createWithGender(login(), ",\"gender\":\"male\"").andExpect(status().isAccepted())), "$.id");
		drain();
		assertThat(this.ai.lastSystem).endsWith(
				"\nThe dreamer ME is a man: the look of ME must describe a man.");
		assertThat(gender(man)).isNull();
	}

	@Test
	void 성별이_없거나_모르는_값이면_지금처럼_만든다() throws Exception {
		for (String g : new String[] { "", ",\"gender\":null", ",\"gender\":\"other\"", ",\"gender\":\"FEMALE\"", ",\"gender\":3" }) {
			Who who = login();
			String id = JsonPath.read(json(createWithGender(who, g).andExpect(status().isAccepted())), "$.id");
			assertThat(gender(id)).isNull();
			drain();
			assertThat(this.ai.lastSystem).isEqualTo(ComicScript.SYSTEM);
		}
	}

	@Test
	void 대본이_실패하거나_만들기_전에_지워도_성별을_비운다() throws Exception {
		this.ai.nextScript(() -> "not json");
		this.ai.nextScript(() -> "not json");
		String failed = JsonPath.read(json(createWithGender(this.me, ",\"gender\":\"male\"")), "$.id");
		drain();
		assertThat((String) JsonPath.read(read(this.me, failed), "$.status")).isEqualTo("failed");
		assertThat(gender(failed)).isNull();

		Who other = login();
		String queued = JsonPath.read(json(createWithGender(other, ",\"gender\":\"female\"")), "$.id");
		call(other, delete("/api/comics/" + queued)).andExpect(status().isNoContent());
		assertThat(gender(queued)).isNull();
	}

	// ---------------------------------------------------------------- 실패 · 거절 (06장)

	@Test
	void NSFW_로_거절되면_refused_이고_하루_몫에서_빠진다() throws Exception {
		this.ai.nextImage(() -> {
			throw FakeComicAi.failure(ComicAiException.Kind.REFUSED, "cf_8007");
		});
		String id = createId(this.me, dreamId());
		drain();

		String r = read(this.me, id);
		assertThat((String) JsonPath.read(r, "$.status")).isEqualTo("refused");
		assertThat((String) JsonPath.read(r, "$.failMessage")).isEqualTo(ComicService.REFUSED_MESSAGE);
		assertThat((List<?>) JsonPath.read(r, "$.imageUrls")).isEmpty();
		assertThat(this.jdbc.queryForList("select ok, error from comic_costs where comic_id = ?::uuid and step = 'image'", id))
			.singleElement().isEqualTo(Map.of("ok", false, "error", "cf_8007"));
		// 끝난 만화에는 받은 꿈 본문이 남지 않는다(처리방침 PR #95 — done · failed · refused 모두)
		assertThat(this.jdbc.queryForMap("select title, dream_text, scenes from comics where id = ?::uuid", id).values())
			.containsOnlyNulls();

		createId(this.me, dreamId());
	}

	@Test
	void 모델이_실패하면_failed_이고_하루_몫에서_빠진다() throws Exception {
		this.ai.nextImage(() -> {
			throw FakeComicAi.failure(ComicAiException.Kind.FAILED, "http_502");
		});
		String id = createId(this.me, dreamId());
		drain();
		String r = read(this.me, id);
		assertThat((String) JsonPath.read(r, "$.status")).isEqualTo("failed");
		assertThat((String) JsonPath.read(r, "$.failMessage")).isEqualTo(ComicService.FAILED_MESSAGE);
		createId(this.me, dreamId());
	}

	@Test
	void 그림_결과가_검열에_걸리면_한_번_다시_그린다() throws Exception {
		this.ai.nextImage(() -> {
			throw FakeComicAi.failure(ComicAiException.Kind.FAILED, "cf_3030");
		});
		String id = createId(this.me, dreamId());
		drain();
		assertThat((String) JsonPath.read(read(this.me, id), "$.status")).isEqualTo("done");
		assertThat(this.ai.drawCalls).hasValue(6);
		assertThat(this.jdbc.queryForList("select error from comic_costs where comic_id = ?::uuid and step = 'image' order by id",
				String.class, id)).containsExactly("cf_3030", null, null, null, null, null);
	}

	@Test
	void 그림_결과가_두_번_검열에_걸리면_failed() throws Exception {
		for (int i = 0; i < 2; i++) {
			this.ai.nextImage(() -> {
				throw FakeComicAi.failure(ComicAiException.Kind.FAILED, "cf_3030");
			});
		}
		String id = createId(this.me, dreamId());
		drain();
		String r = read(this.me, id);
		assertThat((String) JsonPath.read(r, "$.status")).isEqualTo("failed");
		assertThat((String) JsonPath.read(r, "$.failMessage")).isEqualTo(ComicService.FAILED_MESSAGE);
		assertThat(this.ai.drawCalls).hasValue(2);
	}

	@Test
	void 무료_한도를_넘으면_그_만화는_failed_이고_오늘_남은_요청은_503() throws Exception {
		this.ai.nextImage(() -> {
			throw FakeComicAi.failure(ComicAiException.Kind.BUDGET, "cf_3036");
		});
		String id = createId(this.me, dreamId());
		drain();
		String r = read(this.me, id);
		assertThat((String) JsonPath.read(r, "$.status")).isEqualTo("failed");
		assertThat((String) JsonPath.read(r, "$.failMessage")).isEqualTo(ComicService.BUDGET_MESSAGE);

		create(login(), dreamId(), "꿈", "soft").andExpect(status().isServiceUnavailable())
			.andExpect(jsonPath("$.code").value("comic_budget_exhausted"))
			.andExpect(jsonPath("$.message").value("오늘 만화가 마감됐어요. 오전 9시 이후에 다시 만들어 주세요"));
		assertThat(ComicService.BUDGET_MESSAGE).contains("오전 9시 이후에");
	}

	@Test
	void 무료_한도_초과로_막는_것은_30분뿐이다() throws Exception {
		this.ai.nextImage(() -> {
			throw FakeComicAi.failure(ComicAiException.Kind.BUDGET, "cf_4006");
		});
		String id = createId(this.me, dreamId());
		drain();
		create(login(), dreamId(), "꿈", "soft").andExpect(status().isServiceUnavailable());
		// 자정 직후 거절 하나가 하루를 막지 않게 — 30분이 지나면 다시 받는다
		this.jdbc.update("update comics set finished_at = now() - interval '31 minutes' where id = ?::uuid", id);
		create(login(), dreamId(), "꿈", "soft").andExpect(status().isAccepted());
	}

	@Test
	void 대본이_계약에_맞지_않으면_한_번_다시_부른다() throws Exception {
		// 장면에 한글이 섞였다(082 꿈 2에서 실제로 본 것)
		this.ai.nextScript(() -> FakeComicAi.GOOD_SCRIPT.replace("In a long school hallway, ME walks as the hallway stretches endlessly.", "끝없는 복도"));
		String id = createId(this.me, dreamId());
		drain();
		assertThat(this.ai.scriptCalls).hasValue(2);
		assertThat((String) JsonPath.read(read(this.me, id), "$.status")).isEqualTo("done");
		assertThat(this.jdbc.queryForList("select ok, error from comic_costs where comic_id = ?::uuid and step = 'script' order by id", id))
			.extracting(m -> m.get("ok")).containsExactly(false, true);
	}

	private static String spoken() {
		return FakeComicAi.GOOD_SCRIPT.replace("복도를 걸었는데 길이 끝없이 늘어났다", "복도가 끝없이 길어졌어");
	}

	private List<String> captions(String comicId) throws Exception {
		return JsonPath.read(read(this.me, comicId), "$.panels[*].caption");
	}

	@Test
	void 해설이_말하는_말투면_한_번_다시_불러_글말로_받는다() throws Exception {
		this.ai.nextScript(FakeComicAi_spoken());
		String id = createId(this.me, dreamId());
		drain();
		assertThat(this.ai.scriptCalls).hasValue(2);
		assertThat(captions(id).get(0)).isEqualTo("복도를 걸었는데 길이 끝없이 늘어났다");
		assertThat(this.jdbc.queryForList("select error from comic_costs where comic_id = ?::uuid and step = 'script' order by id",
				String.class, id)).containsExactly("spoken_caption", null);
	}

	@Test
	void 두_번_다_말투만_어긋나면_만화는_그대로_만든다() throws Exception {
		this.ai.nextScript(FakeComicAi_spoken());
		this.ai.nextScript(FakeComicAi_spoken());
		String id = createId(this.me, dreamId());
		drain();
		assertThat(this.ai.scriptCalls).hasValue(2);
		assertThat((String) JsonPath.read(read(this.me, id), "$.status")).isEqualTo("done");
		assertThat(captions(id).get(0)).isEqualTo("복도가 끝없이 길어졌어");
	}

	@Test
	void 다시_부른_대본이_계약을_어기면_첫_대본을_쓴다() throws Exception {
		this.ai.nextScript(FakeComicAi_spoken());
		this.ai.nextScript(() -> "만들 수 없습니다");
		String id = createId(this.me, dreamId());
		drain();
		assertThat((String) JsonPath.read(read(this.me, id), "$.status")).isEqualTo("done");
		assertThat(captions(id).get(0)).isEqualTo("복도가 끝없이 길어졌어");
	}

	private static java.util.function.Supplier<String> FakeComicAi_spoken() {
		return ComicApiTest::spoken;
	}

	@Test
	void 대본이_두_번_다_어긋나면_그리지_않고_failed() throws Exception {
		this.ai.nextScript(() -> "죄송하지만 만들 수 없습니다");
		this.ai.nextScript(() -> "{\"cast\":[{\"name\":\"ME\",\"look\":\"x\"}],\"panels\":[]}");
		String id = createId(this.me, dreamId());
		drain();
		assertThat(this.ai.drawCalls).hasValue(0);
		String r = read(this.me, id);
		assertThat((String) JsonPath.read(r, "$.status")).isEqualTo("failed");
		assertThat(this.jdbc.queryForObject("select fail_code from comics where id = ?::uuid", String.class, id))
			.isEqualTo("invalid_script");
		// 원가 기록에는 걸린 검사 이름만 남고 대본 원문은 없다
		assertThat(this.jdbc.queryForList("select error from comic_costs where comic_id = ?::uuid and step = 'script' order by id",
				String.class, id)).containsExactly("invalid_script:no_json", "invalid_script:panel_count");
		assertThat(this.jdbc.queryForMap("select title, dream_text, scenes from comics where id = ?::uuid", id).values())
			.containsOnlyNulls();
	}

	@Test
	void 서버가_죽어_멈춘_만화는_lease_가_지나면_failed() throws Exception {
		String id = createId(this.me, dreamId());
		this.jdbc.update("update comics set status = 'drawing', locked_at = now() - interval '11 minutes' where id = ?::uuid", id);
		this.worker.runOnce();
		assertThat((String) JsonPath.read(read(this.me, id), "$.status")).isEqualTo("failed");
		assertThat(this.jdbc.queryForObject("select fail_code from comics where id = ?::uuid", String.class, id))
			.isEqualTo("interrupted");
		assertThat(this.jdbc.queryForMap("select title, dream_text, scenes from comics where id = ?::uuid", id).values())
			.containsOnlyNulls();
	}

	// ---------------------------------------------------------------- 지우기

	@Test
	void 지우면_204_이고_그림도_지운다_두_번_지워도_204() throws Exception {
		String id = createId(this.me, dreamId());
		drain();
		String key = "comics/" + this.me.id() + "/" + id + "/grid.jpg";
		assertThat(this.storage.has(key)).isTrue();

		call(this.me, delete("/api/comics/" + id)).andExpect(status().isNoContent());
		assertThat(this.storage.has(key)).isFalse();
		call(this.me, get("/api/comics/" + id)).andExpect(status().isNotFound());
		call(this.me, delete("/api/comics/" + id)).andExpect(status().isNoContent());
		assertThat(this.jdbc.queryForMap("select panels, image_key from comics where id = ?::uuid", id).values())
			.containsOnlyNulls();
	}

	@Test
	void 그리는_사이_지우면_올린_그림을_치운다() throws Exception {
		String[] id = new String[1];
		this.ai.nextImage(() -> {
			this.jdbc.update("update comics set deleted_at = now() where id = ?::uuid", id[0]);
			return FakeComicAi.IMAGE;
		});
		id[0] = createId(this.me, dreamId());
		drain();
		assertThat(this.storage.keysUnder("comics/" + this.me.id() + "/")).isEmpty();
		assertThat(this.jdbc.queryForObject("select status from comics where id = ?::uuid", String.class, id[0]))
			.isEqualTo("drawing");
	}

	@Test
	void 계정을_지우면_만화_행과_그림이_사라지고_원가_기록은_남는다() throws Exception {
		String id = createId(this.me, dreamId());
		drain();
		this.deletion.delete(UUID.fromString(this.me.id()));

		assertThat(this.jdbc.queryForObject("select count(*) from comics where user_id = ?::uuid", Long.class, this.me.id()))
			.isZero();
		assertThat(this.storage.keysUnder("comics/" + this.me.id() + "/")).isEmpty();
		assertThat(this.jdbc.queryForObject("select count(*) from comic_costs where comic_id = ?::uuid", Long.class, id))
			.isEqualTo(6);
	}

	// ---------------------------------------------------------------- 03 꿈 나눔에 붙이기

	private String syncDream(Who who) throws Exception {
		String id = dreamId();
		call(who, post("/api/sync/dreams").contentType(MediaType.APPLICATION_JSON).content("""
				{"dreams":[{"id":"%s","recordedAt":"2026-10-10T21:00:00.000Z","title":"복도 꿈","text":"학교 복도",
				"deletedAt":null,"updatedAt":"2026-10-10T21:01:00.000Z"}]}""".formatted(id)))
			.andExpect(status().isOk());
		return id;
	}

	private ResultActions share(Who who, String dreamId, String comicId) throws Exception {
		return call(who, post("/api/community/posts").contentType(MediaType.APPLICATION_JSON).content("""
				{"dreamId":"%s","title":"복도 꿈","dreamText":"학교 복도","dreamRecordedAt":"2026-10-10T21:00:00.000Z",
				"body":"","comicId":%s}""".formatted(dreamId, comicId == null ? "null" : "\"" + comicId + "\"")));
	}

	@Test
	void 다_만든_만화를_붙여_올리면_그림을_글_쪽으로_복사하고_상세에_컷_글까지_준다() throws Exception {
		String dream = syncDream(this.me);
		String comic = createId(this.me, dream);
		drain();

		String postId = JsonPath.read(json(share(this.me, dream, comic).andExpect(status().isCreated())
			.andExpect(jsonPath("$.hasComic").value(true))), "$.id");
		String copy = "posts/" + postId + "/comic.jpg";
		assertThat(this.storage.has(copy)).isTrue();

		String detail = json(call(null, get("/api/community/posts/" + postId)).andExpect(status().isOk()));
		assertThat((String) JsonPath.read(detail, "$.comicUrl")).contains(copy);
		assertThat((String) JsonPath.read(detail, "$.comic.layout")).isEqualTo("grid2x2");
		assertThat((List<String>) JsonPath.read(detail, "$.comic.imageUrls")).singleElement().asString().contains(copy);
		assertThat((List<?>) JsonPath.read(detail, "$.comic.panels")).hasSize(4);
		assertThat((String) JsonPath.read(detail, "$.comic.panels[3].dialogue")).isEqualTo("늦었잖아");

		// 원래 만화를 지워도 글의 만화는 남는다
		call(this.me, delete("/api/comics/" + comic)).andExpect(status().isNoContent());
		assertThat(this.storage.has(copy)).isTrue();
		call(null, get("/api/community/posts/" + postId)).andExpect(jsonPath("$.comic.layout").value("grid2x2"));

		// 글을 지우면 복사본도 지운다
		call(this.me, delete("/api/community/posts/" + postId)).andExpect(status().isNoContent());
		assertThat(this.storage.has(copy)).isFalse();
	}

	@Test
	void 만화_없이_올린_글은_hasComic_false_이고_comic_은_null() throws Exception {
		String dream = syncDream(this.me);
		String postId = JsonPath.read(json(share(this.me, dream, null).andExpect(status().isCreated())
			.andExpect(jsonPath("$.hasComic").value(false))), "$.id");
		call(null, get("/api/community/posts/" + postId)).andExpect(jsonPath("$.comic").doesNotExist())
			.andExpect(jsonPath("$.comicUrl").doesNotExist());
	}

	@Test
	void 남의_것이거나_다_만들지_않은_만화는_400_invalid_comic_이고_글도_올라가지_않는다() throws Exception {
		Who other = login();
		String othersComic = createId(other, dreamId());
		drain();
		String dream = syncDream(this.me);
		share(this.me, dream, othersComic).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("invalid_comic"));

		String mine = createId(this.me, dreamId());
		share(this.me, dream, mine).andExpect(status().isBadRequest());
		share(this.me, dream, "not-a-uuid").andExpect(status().isBadRequest());

		call(this.me, get("/api/community/dreams/" + dream + "/post")).andExpect(jsonPath("$.postId").doesNotExist());
	}

	@Test
	void 계정을_지우면_칸이_비어_있는_글의_그림_복사본도_지운다() throws Exception {
		// 계정 삭제가 목록을 뽑은 뒤 들어온 글 · 글 삭제 때 못 지운 복사본처럼, 행이 그림을 가리키지 않는데 S3 에는 남은 것
		String dream = syncDream(this.me);
		String postId = JsonPath.read(json(share(this.me, dream, null).andExpect(status().isCreated())), "$.id");
		this.storage.put("posts/" + postId + "/comic.jpg", FakeComicAi.IMAGE, "image/jpeg");

		this.deletion.delete(UUID.fromString(this.me.id()));
		assertThat(this.storage.keysUnder("posts/" + postId + "/")).isEmpty();
	}

	@Test
	void 계정을_지우면_글에_붙인_만화_그림도_지운다() throws Exception {
		String dream = syncDream(this.me);
		String comic = createId(this.me, dream);
		drain();
		String postId = JsonPath.read(json(share(this.me, dream, comic).andExpect(status().isCreated())), "$.id");

		this.deletion.delete(UUID.fromString(this.me.id()));
		assertThat(this.storage.keysUnder("posts/" + postId + "/")).isEmpty();
		assertThat(this.jdbc.queryForMap("select comic_layout, comic_image_key, comic_panels from posts where id = ?::uuid",
				postId).values()).containsOnlyNulls();
	}
}
