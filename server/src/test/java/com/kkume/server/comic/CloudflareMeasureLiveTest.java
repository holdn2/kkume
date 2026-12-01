package com.kkume.server.comic;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.web.client.RestClient;

import tools.jackson.databind.json.JsonMapper;

/**
 * 말하는 인물 쪽 · 배경 맞추기(문서 117 S2 · S3)를 진짜 Workers AI 로 재 본다. 꿈 하나에 약 650뉴런. 평소에는 돌지 않는다.
 *
 * <pre>KKUME_CF_KEY_FILE=… KKUME_MEASURE=1,2,3 ./gradlew test --tests '*CloudflareMeasureLiveTest'</pre>
 *
 * {@code KKUME_MEASURE}는 아래 {@link #DREAMS}의 번호(1부터)다. 그림은 {@code build/measure/<번호>.jpg}, 대본 · 프롬프트 ·
 * 뉴런은 {@code build/measure/<번호>.txt}에 남긴다 — 사람이 눈으로 센다. 키 파일 내용은 출력하지 않는다.
 */
@EnabledIfEnvironmentVariable(named = "KKUME_CF_KEY_FILE", matches = ".+")
class CloudflareMeasureLiveTest {

	/** 1~3은 문서 094의 꿈(배경 비교의 기준 그림이 102에 있다). 4~5는 대사가 많은 꿈 */
	static final List<String[]> DREAMS = List.of(
			new String[] { "soft", "고양이 버스",
					"커다란 주황색 고양이가 운전하는 버스를 탔다. 나는 맨 뒷자리에 앉았고 고양이 기사가 뒤를 돌아보며 웃었다. 버스는 구름 위로 날아올랐고 나는 창밖으로 손을 흔들었다. 내릴 때 고양이 기사가 나에게 표를 건넸다." },
			new String[] { "soft", "할머니 시장",
					"돌아가신 할머니와 시장에 갔다. 할머니는 빨간 앞치마를 두르고 떡을 팔고 있었다. 나는 할머니 옆에서 손님에게 떡을 건넸다. 갑자기 시장이 바다로 변했고 할머니가 노를 저어 나를 배에 태워 주었다." },
			new String[] { "ink", "부엉이 선생님",
					"시험 날인데 친구 지훈이가 내 자리에 앉아 있었다. 선생님은 거대한 부엉이였다. 지훈이가 내 시험지를 들고 도망갔고 나는 복도를 따라 뛰었다. 부엉이 선생님이 날아와 발톱으로 지훈이를 붙잡았다." },
			new String[] { "ink", "헤어진 친구",
					"오래전에 헤어진 친구가 우리 집 앞에 서 있었다. 들어오라고 했더니 신발을 신은 채 거실까지 들어왔다. 왜 안 벗냐고 묻자 친구는 곧 갈 거라고 했다. 친구가 일어서면서 이번엔 네가 와야 한다고 말했다." },
			new String[] { "soft", "편의점 손님",
					"편의점에서 일하는데 할아버지 손님이 계속 같은 우유를 사 갔다. 세 번째에 왜 자꾸 사냐고 물었더니 할아버지가 고양이들 줄 거라고 했다. 가게 밖을 보니 고양이 열 마리가 줄을 서 있었다. 할아버지가 나에게도 우유 하나를 건넸다." });

	@Test
	void 꿈을_골라_한_편씩_그린다() throws Exception {
		Map<String, String> key = Files.readAllLines(Path.of(System.getenv("KKUME_CF_KEY_FILE"))).stream()
			.map(String::strip)
			.filter(l -> !l.startsWith("#") && l.contains("="))
			.collect(Collectors.toMap(l -> l.substring(0, l.indexOf('=')).strip(), l -> l.substring(l.indexOf('=') + 1).strip(),
					(a, b) -> a));
		JsonMapper json = JsonMapper.builder().build();
		CloudflareComicAi ai = CloudflareComicAi.create(RestClient.builder(), json, new ComicProperties.Cloudflare(
				key.get("ACCOUNT_ID"), key.get("API_TOKEN"), "@cf/openai/gpt-oss-120b",
				"@cf/black-forest-labs/flux-2-klein-4b", Duration.ofSeconds(90)));
		Path out = Files.createDirectories(Path.of("build/measure"));
		// 하나라도 못 그리면 끝에 실패로 알린다 — 대본 실패를 건너뛴 채 통과하면 측정이 된 줄 안다(Codex 리뷰)
		List<String> failed = new ArrayList<>();

		for (String n : System.getenv().getOrDefault("KKUME_MEASURE", "1").split(",")) {
			String[] dream = DREAMS.get(Integer.parseInt(n.strip()) - 1);
			// KKUME_STYLE 로 그림체를 바꿔 같은 꿈을 잴 수 있다(흑백 펜 확인, 이슈 #207)
			String style = System.getenv().getOrDefault("KKUME_STYLE", dream[0]);
			// 지난번 그림이 남아 이번 결과로 보이지 않게
			Files.deleteIfExists(out.resolve(n.strip() + ".jpg"));
			Files.deleteIfExists(out.resolve(n.strip() + "-raw.jpg"));
			StringBuilder log = new StringBuilder();
			double neurons = 0;

			ComicScript script = null;
			for (int attempt = 0; attempt < 2 && script == null; attempt++) {
				ComicAi.Reply<String> reply = ai.script(ComicScript.system(null), ComicScript.userMessage(dream[1], dream[2]));
				neurons += ComicPricing.neurons(reply.usage().usd()).doubleValue();
				ComicScript.Checked checked = ComicScript.check(json, reply.value());
				log.append("대본 ").append(attempt + 1).append(" 검사: ").append(checked.problem()).append('\n').append(reply.value()).append("\n\n");
				script = checked.script();
			}
			if (script == null) {
				Files.writeString(out.resolve(n.strip() + ".txt"), log);
				System.out.println(n + " 대본 실패");
				failed.add(n.strip() + " 대본");
				continue;
			}

			// 그림이 도중에 실패해도(검열 두 번 등) 대본 · 그린 컷 프롬프트는 남긴다(PR #191 리뷰)
			try {
			int people = script.cast().size();
			ComicAi.Reply<byte[]> lineup = ai.draw(script.lineupPrompt(style), people > 1 ? 1024 : 512, 512, List.of());
			neurons += ComicPricing.neurons(lineup.usage().usd()).doubleValue();
			// 일꾼과 같다 — 흑백 펜은 참조로 넣는 기준 그림부터 회색조
			boolean ink = ComicScript.isInk(style);
			List<byte[]> pieces = ComicImages.split(ink ? ComicImages.grayscale(lineup.value()) : lineup.value(), people);
			List<byte[]> cells = new ArrayList<>();
			for (int i = 0; i < ComicScript.PANELS; i++) {
				ComicScript fixed = script;
				List<byte[]> refs = script.scenes().get(i).who().stream().map(w -> pieces.get(fixed.castIndex(w))).toList();
				String prompt = script.panelPrompt(i, style);
				ComicAi.Reply<byte[]> cell;
				try {
					cell = ai.draw(prompt, 512, 512, refs);
				}
				catch (ComicAiException ex) {
					// 일꾼과 같다 — 검열(3030)이면 한 번 다시
					if (!CloudflareComicAi.OUTPUT_FLAGGED.equals(ex.code())) {
						throw ex;
					}
					log.append("컷 ").append(i + 1).append(" 3030 — 다시\n");
					cell = ai.draw(prompt, 512, 512, refs);
				}
				neurons += ComicPricing.neurons(cell.usage().usd()).doubleValue();
				ComicScript.Scene s = script.scenes().get(i);
				log.append("컷 ").append(i + 1).append(" who=").append(s.who()).append(" speaker=").append(s.speaker())
					.append(" side=").append(s.side()).append(" 대사=").append(s.dialogue()).append('\n')
					.append("  ").append(prompt).append('\n');
				cells.add(cell.value());
			}
			byte[] grid = ComicImages.grid(cells);
			// 모델이 준 그대로(회색조 전)도 남겨 프롬프트만으로 얼마나 흑백인지 잰다
			Files.write(out.resolve(n.strip() + "-raw.jpg"), grid);
			Files.write(out.resolve(n.strip() + ".jpg"), ink ? ComicImages.grayscale(grid) : grid);
			System.out.println(n + " 완료 " + String.format("%.1f", neurons) + "뉴런");
			}
			catch (RuntimeException ex) {
				log.append("\n실패: ").append(ex.getMessage()).append('\n');
				failed.add(n.strip() + " 그림 " + ex.getMessage());
			}
			finally {
				log.append("\n뉴런 합(그린 데까지) ").append(String.format("%.1f", neurons)).append('\n');
				Files.writeString(out.resolve(n.strip() + ".txt"), log);
			}
		}
		if (!failed.isEmpty()) {
			throw new AssertionError("못 그린 꿈: " + failed);
		}
	}
}
