package com.kkume.server.comic;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** 대본 검사(문서 081 06장 "서버가 검사할 것") · 인물 방식 D(문서 100 2장) */
class ComicScriptTest {

	private final JsonMapper json = JsonMapper.builder().build();

	private static final String GOOD = FakeComicAi.GOOD_SCRIPT;

	@Test
	void 앞뒤에_말이_붙어도_가장_바깥_객체를_읽는다() {
		ComicScript s = ComicScript.parse(this.json, "다음과 같습니다:\n```json\n" + GOOD + "\n```").orElseThrow();
		assertThat(s.cast()).extracting(ComicScript.Member::name).containsExactly("ME", "PUPPY");
		assertThat(s.cast().get(0).look()).startsWith("a young adult");
		assertThat(s.scenes()).hasSize(4);
		assertThat(s.panels().get(3).dialogue()).isEqualTo("늦었잖아");
	}

	@Test
	void 컷이_4개가_아니면_어긋난_것이다() {
		String three = GOOD.replaceFirst(",\\s*\\{\"scene\":\"Behind the last door[^}]*\\}", "");
		assertThat(ComicScript.parse(this.json, three)).isEmpty();
	}

	@Test
	void 인물이나_장면에_한글이_있으면_어긋난_것이다() {
		assertThat(ComicScript.parse(this.json, GOOD.replace("grey hoodie", "회색 후드"))).isEmpty();
		assertThat(ComicScript.parse(this.json, GOOD.replace("bright blue sea", "파란 바다"))).isEmpty();
	}

	@Test
	void 어긋나면_걸린_검사_이름을_돌려준다() {
		assertThat(ComicScript.check(this.json, GOOD).problem()).isNull();
		assertThat(ComicScript.check(this.json, null).problem()).isEqualTo("empty");
		assertThat(ComicScript.check(this.json, " ").problem()).isEqualTo("empty");
		assertThat(ComicScript.check(this.json, "만들 수 없습니다").problem()).isEqualTo("no_json");
		assertThat(ComicScript.check(this.json, "{not json}").problem()).isEqualTo("bad_json");
		assertThat(ComicScript.check(this.json, "{\"panels\":[]}").problem()).isEqualTo("no_cast");
		assertThat(ComicScript.check(this.json, "{\"cast\":[],\"panels\":[]}").problem()).isEqualTo("no_cast");
		// 첫 인물은 꿈꾼 사람 ME · 이름표는 영어 대문자 · 겹치지 않음
		assertThat(ComicScript.check(this.json, GOOD.replace("\"name\":\"ME\"", "\"name\":\"DREAMER\"")).problem())
			.isEqualTo("cast_name");
		assertThat(ComicScript.check(this.json, GOOD.replace("\"name\":\"PUPPY\"", "\"name\":\"ME\"")).problem())
			.isEqualTo("cast_name");
		assertThat(ComicScript.check(this.json, GOOD.replace("\"name\":\"PUPPY\"", "\"name\":\"강아지\"")).problem())
			.isEqualTo("cast_name");
		assertThat(ComicScript.check(this.json, GOOD.replace("\"a small white puppy with a red collar\"", "null")).problem())
			.isEqualTo("cast_look");
		assertThat(ComicScript.check(this.json, GOOD.replace("grey hoodie", "회색 후드")).problem()).isEqualTo("cast_hangul");
		assertThat(ComicScript.check(this.json, "{\"cast\":[{\"name\":\"ME\",\"look\":\"x\"}],\"panels\":[]}").problem())
			.isEqualTo("panel_count");
		assertThat(ComicScript.check(this.json, GOOD.replace("\"Another door shows the same ocean.\"", "null")).problem())
			.isEqualTo("no_scene");
		assertThat(ComicScript.check(this.json, GOOD.replace("bright blue sea", "파란 바다")).problem()).isEqualTo("scene_hangul");
		assertThat(ComicScript.check(this.json, GOOD.replace("\"복도를 걸었는데 길이 끝없이 늘어났다\"", "\"\"")).problem())
			.isEqualTo("no_caption");
	}

	@Test
	void 이름표는_대문자로_맞추고_컷_인물은_who_와_장면에_나온_이름을_인물_순서로_모은다() {
		ComicScript s = ComicScript.parse(this.json, GOOD.replace("\"name\":\"PUPPY\"", "\"name\":\"puppy\"")
			.replace("\"who\":[\"ME\"],\"caption\":\"첫", "\"who\":[\"GHOST\",\"me\"],\"caption\":\"첫")).orElseThrow();
		assertThat(s.cast().get(1).name()).isEqualTo("PUPPY");
		assertThat(s.scenes().get(0).who()).containsExactly("ME");
		// 모르는 이름(GHOST)은 버린다
		assertThat(s.scenes().get(1).who()).containsExactly("ME");
		assertThat(s.scenes().get(2).who()).isEmpty();
		// who 에는 PUPPY 만 적었지만 장면 문장에 ME 가 나온다
		assertThat(s.scenes().get(3).who()).containsExactly("ME", "PUPPY");
		assertThat(s.castIndex("PUPPY")).isEqualTo(1);
	}

	@Test
	void 인물이_넷을_넘으면_앞의_넷만_쓴다() {
		String many = GOOD.replace("{\"name\":\"PUPPY\",\"look\":\"a small white puppy with a red collar\"}",
				"{\"name\":\"PUPPY\",\"look\":\"a puppy\"},{\"name\":\"CAT\",\"look\":\"a cat\"},{\"name\":\"OWL\",\"look\":\"an owl\"},"
						+ "{\"name\":\"FOX\",\"look\":\"a fox\"}");
		ComicScript s = ComicScript.parse(this.json, many).orElseThrow();
		assertThat(s.cast()).extracting(ComicScript.Member::name).containsExactly("ME", "PUPPY", "CAT", "OWL");
	}

	@Test
	void JSON_이_아니거나_비었으면_어긋난_것이다() {
		assertThat(ComicScript.parse(this.json, "만들 수 없습니다")).isEmpty();
		assertThat(ComicScript.parse(this.json, "{not json}")).isEmpty();
		assertThat(ComicScript.parse(this.json, null)).isEmpty();
		assertThat(ComicScript.parse(this.json, GOOD.replace("\"복도를 걸었는데 길이 끝없이 늘어났다\"", "\"\""))).isEmpty();
	}

	@Test
	void 해설은_30자_대사는_20자에서_자른다() {
		String longCaption = "가".repeat(40);
		String longLine = "나".repeat(25);
		String s = GOOD.replace("복도를 걸었는데 길이 끝없이 늘어났다", longCaption).replace("바다다!", longLine);
		ComicScript script = ComicScript.parse(this.json, s).orElseThrow();
		assertThat(script.panels().get(0).caption()).hasSize(30);
		assertThat(script.panels().get(1).dialogue()).hasSize(20);
	}

	@Test
	void 자를_때_이모지를_반으로_가르지_않는다() {
		assertThat(ComicScript.cut("😀".repeat(25), 20)).isEqualTo("😀".repeat(20));
	}

	private ComicScript withCaption(String caption) {
		return ComicScript.parse(this.json, GOOD.replace("복도를 걸었는데 길이 끝없이 늘어났다", caption)).orElseThrow();
	}

	@Test
	void 해설이_말하는_어미로_끝나면_말투가_어긋난_것이다() {
		assertThat(withCaption("기사님이 고양이였어").spokenCaption()).isTrue();
		assertThat(withCaption("생선을 받았어요.").spokenCaption()).isTrue();
		assertThat(withCaption("달에 도착했어!").spokenCaption()).isTrue();
		assertThat(withCaption("정말 신기했죠 😀").spokenCaption()).isTrue();
		assertThat(ComicScript.spoken("복도가 끝없이 길어졌어")).isTrue();
		assertThat(ComicScript.spoken("학교에 갔어")).isTrue();
		assertThat(ComicScript.spoken("하늘을 봤어...")).isTrue();
		assertThat(ComicScript.spoken("이상한 꿈이야")).isTrue();
	}

	@Test
	void 글말_과거형이나_어로_끝나는_명사는_괜찮다() {
		assertThat(withCaption("복도가 끝없이 길어졌다").spokenCaption()).isFalse();
		assertThat(withCaption("기사님은 고양이였다.").spokenCaption()).isFalse();
		assertThat(withCaption("냉장고 속 고등어").spokenCaption()).isFalse();
		assertThat(ComicScript.spoken("하늘을 날았다!")).isFalse();
		assertThat(ComicScript.spoken("마지막 정류장은 달")).isFalse();
		assertThat(ComicScript.spoken("기다리던 강아지")).isFalse();
		assertThat(ComicScript.spoken("바다 위로 떠오른 해")).isFalse();
		assertThat(ComicScript.spoken("")).isFalse();
		assertThat(ComicScript.SYSTEM).contains("Never use spoken endings", "ENGLISH ONLY, no Hangul",
				"translate them into English even though the dream is written in Korean");
	}

	@Test
	void 대본_프롬프트는_인물을_이름표로만_부르고_대명사를_막는다() {
		assertThat(ComicScript.SYSTEM).contains("The first cast member is the dreamer and is always named ME",
				"at most 4 cast members", "refer to characters ONLY by their cast name in capitals",
				"Never use pronouns", "Say where inside the setting", "\"settings\"", "\"speaker\"",
				"never more than 2");
	}

	@Test
	void 기준_그림은_인물을_왼쪽부터_순서대로_세운다() {
		ComicScript s = ComicScript.parse(this.json, GOOD).orElseThrow();
		assertThat(s.lineupPrompt("ink")).contains("Character reference sheet", "plain white background",
				"From left to right: 1. a young adult with short black hair wearing a grey hoodie; 2. a small white puppy with a red collar.",
				"black and white ink manga style");
	}

	@Test
	void 컷_프롬프트는_그_컷_인물만_참조로_짝짓고_글자_금지로_끝난다() {
		ComicScript s = ComicScript.parse(this.json, GOOD).orElseThrow();
		String last = s.panelPrompt(3, "soft");
		assertThat(last).contains("not split into smaller panels",
				"image 1 is ME (a young adult with short black hair wearing a grey hoodie); image 2 is PUPPY (a small white puppy with a red collar)",
				"Draw the place of the scene in detail", "Scene: Behind the last door, PUPPY waits for ME.", "pastel watercolor");
		assertThat(last).endsWith("Reminder: no speech bubbles, no text, no letters, no signs or writing anywhere in the image.");
		assertThat(s.panelPrompt(2, "soft")).contains("No people or animals in this panel.").doesNotContain("image 1");
	}

	@Test
	void 제목이_있으면_본문_앞에_붙인다() {
		assertThat(ComicScript.userMessage("제목", "본문")).isEqualTo("제목\n\n본문");
		assertThat(ComicScript.userMessage(" ", "본문")).isEqualTo("본문");
	}

	// ---------------------------------------------------------------- 말하는 인물 · 배경(문서 117 S2 · S3)

	/** 컷마다 대사를 넣은 대본. 2컷은 인물이 둘이고 말하는 인물을 적었다 */
	private static final String TALKY = """
			{"cast":[{"name":"ME","look":"a girl in a yellow raincoat"},{"name":"CAT","look":"a big orange cat in a blue cap"}],
			 "settings":["a yellow city bus flying above pink clouds at sunset, warm golden light","a small bus stop on the moon at night, silver dust, black sky"],
			 "panels":[
			  {"setting":1,"scene":"At the front of the bus, CAT drives.","who":["CAT"],"caption":"고양이가 버스를 몰았다","dialogue":"출발합니다"},
			  {"setting":1,"scene":"In the back seat, ME waves while CAT looks back.","who":["ME","CAT"],"caption":"고양이가 뒤를 돌아봤다","dialogue":"안녕!","speaker":"me"},
			  {"setting":"2","scene":"At the bus stop, ME steps off.","who":["ME"],"caption":"달에 내렸다","dialogue":null,"speaker":"ME"},
			  {"setting":7,"scene":"At the door, CAT gives ME a ticket.","who":["ME","CAT"],"caption":"표를 받았다","dialogue":"또 와","speaker":"GHOST"}]}""";

	@Test
	void 대사의_주인은_그_컷_인물이어야_하고_좌우는_컷_순서로_번갈아_정한다() {
		ComicScript s = ComicScript.parse(this.json, TALKY).orElseThrow();
		// 1컷: 말하는 인물을 적지 않았지만 컷에 하나뿐이다 → CAT, 첫 컷이라 왼쪽
		assertThat(s.scenes().get(0).speaker()).isEqualTo("CAT");
		// 2컷: 소문자로 적어도 이름표로 맞춘다, 두 번째 컷이라 오른쪽
		assertThat(s.scenes().get(1).speaker()).isEqualTo("ME");
		// 3컷: 대사가 없으면 적어 둔 인물이 있어도 없다
		assertThat(s.scenes().get(2).speaker()).isNull();
		// 4컷: 컷에 없는 인물이면 모른다고 본다 — 대본은 받는다
		assertThat(s.scenes().get(3).speaker()).isNull();
		assertThat(s.panels()).extracting(ComicScript.Panel::speaker).containsExactly("left", "right", null, null);
	}

	@Test
	void 인물이_여럿인데_말하는_인물을_적지_않으면_정하지_않는다() {
		// GOOD 의 4컷은 ME · PUPPY 둘이고 speaker 가 없다. 2컷은 ME 혼자라 ME
		ComicScript s = ComicScript.parse(this.json, GOOD).orElseThrow();
		assertThat(s.panels()).extracting(ComicScript.Panel::speaker).containsExactly(null, "right", null, null);
	}

	@Test
	void 배경은_컷이_고른_번호를_쓰고_번호가_틀리면_장면_문장만으로_그린다() {
		ComicScript s = ComicScript.parse(this.json, TALKY).orElseThrow();
		assertThat(s.scenes().get(0).setting()).startsWith("a yellow city bus");
		// 문자열 "2" 도 받는다
		assertThat(s.scenes().get(2).setting()).startsWith("a small bus stop on the moon");
		// 없는 번호(7) — 첫 배경을 끼워 넣지 않는다. 모델이 다른 장소를 그리려던 컷일 수 있다
		assertThat(s.scenes().get(3).setting()).isNull();
		assertThat(s.panelPrompt(3, "soft")).contains("Draw the place of the scene in detail").doesNotContain("Setting,");
	}

	@Test
	void 번호를_적지_않은_컷은_첫_배경이다() {
		ComicScript s = ComicScript.parse(this.json, TALKY.replace("{\"setting\":1,\"scene\":\"At the front", "{\"scene\":\"At the front"))
			.orElseThrow();
		assertThat(s.scenes().get(0).setting()).startsWith("a yellow city bus");
	}

	@Test
	void 배경이_없으면_예전처럼_그린다() {
		ComicScript s = ComicScript.parse(this.json, GOOD).orElseThrow();
		assertThat(s.scenes()).extracting(ComicScript.Scene::setting).containsOnlyNulls();
		assertThat(s.panelPrompt(0, "soft")).contains("Draw the place of the scene in detail").doesNotContain("Setting,");
	}

	/** 한글 배경은 그 자리만 버린다. 어느 컷도 고르지 않은 배경 하나로 만화 전체가 실패하지 않는다(Codex 리뷰) */
	@Test
	void 한글이_섞인_배경은_그_자리만_버리고_대본은_받는다() {
		ComicScript s = ComicScript.parse(this.json, TALKY.replace("silver dust", "은빛 먼지")).orElseThrow();
		assertThat(s.scenes().get(0).setting()).startsWith("a yellow city bus");
		// 2번 자리를 고른 3컷은 장면 문장만으로
		assertThat(s.scenes().get(2).setting()).isNull();
	}

	/** 빈 항목이 끼어 있어도 번호는 원래 자리를 가리킨다(PR #191 리뷰) */
	@Test
	void 빈_배경_항목이_있어도_번호가_밀리지_않는다() {
		String gap = TALKY.replace("\"settings\":[\"a yellow city bus", "\"settings\":[null,\"a yellow city bus");
		ComicScript s = ComicScript.parse(this.json, gap).orElseThrow();
		// 1번은 빈 자리 → 배경 없음. 2번은 버스(원래 자리) — 달이 아니다
		assertThat(s.scenes().get(0).setting()).isNull();
		assertThat(s.scenes().get(2).setting()).startsWith("a yellow city bus");
	}

	@Test
	void 정수가_아닌_번호는_2로_자르지_않는다() {
		ComicScript s = ComicScript.parse(this.json, TALKY.replace("\"setting\":\"2\"", "\"setting\":2.5")).orElseThrow();
		assertThat(s.scenes().get(2).setting()).isNull();
	}

	@Test
	void 배경은_둘까지만_쓴다() {
		ComicScript s = ComicScript.parse(this.json, TALKY.replace("black sky\"]", "black sky\",\"a third place\"]")
			.replace("\"setting\":7", "\"setting\":3")).orElseThrow();
		assertThat(s.scenes().get(3).setting()).isNull();
	}

	/** 같은 인물이 연달아 말하면 같은 쪽 — 컷 순서로만 번갈아 두면 두 사람 자리가 통째로 뒤집힌다(Codex 리뷰) */
	@Test
	void 같은_인물이_이어_말하면_같은_쪽이고_다른_인물이면_반대쪽이다() {
		String json = TALKY.replace("\"dialogue\":\"안녕!\",\"speaker\":\"me\"", "\"dialogue\":\"출발!\",\"speaker\":\"cat\"")
			.replace("\"dialogue\":\"또 와\",\"speaker\":\"GHOST\"", "\"dialogue\":\"고마워\",\"speaker\":\"ME\"");
		ComicScript s = ComicScript.parse(this.json, json).orElseThrow();
		// 1컷 CAT 왼쪽(첫 대사는 컷 순서 자리) → 2컷 CAT 또 → 왼쪽 그대로 → 4컷 ME → 반대쪽
		assertThat(s.panels()).extracting(ComicScript.Panel::speaker).containsExactly("left", "left", null, "right");
	}

	@Test
	void 배경_문장에_간판_글자를_쓰지_않게_한다() {
		assertThat(ComicScript.SYSTEM).contains("No signs, written words or quotes", "time of day or weather clearly changes");
	}

	@Test
	void 컷_프롬프트에_말하는_인물의_쪽과_배경_문장을_그대로_넣는다() {
		ComicScript s = ComicScript.parse(this.json, TALKY).orElseThrow();
		assertThat(s.panelPrompt(0, "soft")).contains("CAT is in the left half of the panel.",
				"Setting, the same in every panel set here: a yellow city bus flying above pink clouds at sunset, warm golden light.",
				"Draw this setting in detail as the background.")
			.doesNotContain("Draw the place of the scene");
		assertThat(s.panelPrompt(1, "soft"))
			.contains("ME is in the right half of the panel and the other characters are in the left half.");
		assertThat(s.panelPrompt(2, "soft")).doesNotContain("half of the panel");
		// 같은 배경(1번)을 고른 1 · 2컷은 배경 문장이 글자까지 같다
		String bg = "Setting, the same in every panel set here: a yellow city bus flying above pink clouds at sunset, warm golden light.";
		assertThat(s.panelPrompt(0, "soft")).contains(bg);
		assertThat(s.panelPrompt(1, "soft")).contains(bg);
	}

	/** speaker 를 넣기 전에 만든 만화 · 글의 컷도 읽힌다 — 앱에는 null 로 가고 앱이 번갈아 둔다 */
	@Test
	void 예전에_저장한_컷은_speaker_없이_읽힌다() {
		List<ComicScript.Panel> old = this.json.readValue("[{\"caption\":\"해설\",\"dialogue\":\"대사\"}]",
				new TypeReference<List<ComicScript.Panel>>() {
				});
		assertThat(old.get(0).speaker()).isNull();
		assertThat(old.get(0).dialogue()).isEqualTo("대사");
	}
}
