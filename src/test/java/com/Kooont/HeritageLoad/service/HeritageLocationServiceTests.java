package com.Kooont.HeritageLoad.service;

import com.Kooont.HeritageLoad.dto.HeritageLocationDto;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;

/** 국가유산청 목록 XML(실제 응답 형식)에서 좌표 목록을 만드는 로직 테스트. */
class HeritageLocationServiceTests {

	private static String item(String kdcd, String asno, String name, String lng, String lat) {
		return """
				<item>
					<sn>1</sn>
					<no>1</no>
							<ccmaName><![CDATA[국보]]></ccmaName>
							<ccbaMnm1><![CDATA[%s]]></ccbaMnm1>
							<ccbaMnm2><![CDATA[漢字]]></ccbaMnm2>
							<ccbaCtcdNm><![CDATA[서울]]></ccbaCtcdNm>
							<ccsiName><![CDATA[중구]]></ccsiName>
							<ccbaKdcd>%s</ccbaKdcd>
							<ccbaCtcd>11</ccbaCtcd>
							<ccbaAsno>%s</ccbaAsno>
							<ccbaCncl>N</ccbaCncl>
							<longitude>%s</longitude>
							<latitude>%s</latitude>
				</item>
				""".formatted(name, kdcd, asno, lng, lat);
	}

	private static String page(int total, String... items) {
		return """
				<?xml version="1.0" encoding="utf-8"?>



				<result>
				<totalCnt>%d</totalCnt>
				<pageUnit>500</pageUnit>
				<pageIndex>1</pageIndex>
				%s
				</result>
				""".formatted(total, String.join("\n", items)).stripLeading();
	}

	@Test
	void parsesItemsAndSkipsMissingCoordinates() {
		HeritageLocationService.ParsedPage parsed = HeritageLocationService.parsePage(page(3,
				item("11", "0000010000000", "서울 숭례문", "126.975312652739", "37.559975221378"),
				item("11", "0000020000000", "좌표 없는 유산", "0", "0"),
				item("11", "0000030000000", "좌표 비어 있음", "", "")));

		assertThat(parsed).isNotNull();
		assertThat(parsed.total()).isEqualTo(3);
		assertThat(parsed.itemCount()).isEqualTo(3);
		assertThat(parsed.locations()).containsExactly(new HeritageLocationDto(
				"11", "0000010000000", "11", "서울 숭례문", "국보", "서울", "중구", 37.559975, 126.975313));
	}

	@Test
	void returnsNullForBrokenXml() {
		assertThat(HeritageLocationService.parsePage("")).isNull();
		assertThat(HeritageLocationService.parsePage("<html>error</html>")).isNull();
		assertThat(HeritageLocationService.parsePage("<result><item>")).isNull();
	}

	@Test
	void loadsEveryPageOfEveryKind() {
		Map<String, String> responses = new HashMap<>();
		// 보물(12)은 2페이지로 나뉘어 온다고 가정
		responses.put("11-1", page(1, item("11", "1", "국보1", "127.0", "37.0")));
		responses.put("12-1", page(2, item("12", "1", "보물1", "127.1", "37.1")));
		responses.put("12-2", page(2, item("12", "2", "보물2", "127.2", "37.2")));
		responses.put("13-1", page(1, item("13", "1", "사적1", "0", "0")));
		List<String> requested = new ArrayList<>();

		HeritageLocationService service = new HeritageLocationService(fakeFetcher(responses, requested));
		service.refresh();

		HeritageLocationService.Snapshot snapshot = service.getSnapshot();
		assertThat(snapshot).isNotNull();
		assertThat(snapshot.body().totals()).containsEntry("11", 1).containsEntry("12", 2).containsEntry("13", 1);
		assertThat(snapshot.body().items()).extracting(HeritageLocationDto::name)
				.containsExactly("국보1", "보물1", "보물2");
		assertThat(snapshot.etag()).startsWith("W/\"").endsWith("\"");
		assertThat(requested).startsWith("11-1", "12-1", "12-2", "13-1");
	}

	@Test
	void keepsPreviousListWhenRefreshFails() {
		Map<String, String> responses = new HashMap<>();
		responses.put("11-1", page(1, item("11", "1", "국보1", "127.0", "37.0")));
		responses.put("12-1", page(1, item("12", "1", "보물1", "127.1", "37.1")));
		responses.put("13-1", page(1, item("13", "1", "사적1", "127.2", "37.2")));

		HeritageLocationService service = new HeritageLocationService(fakeFetcher(responses, new ArrayList<>()));
		service.refresh();
		HeritageLocationService.Snapshot first = service.getSnapshot();

		// 사적 목록이 깨져서 온 경우
		responses.put("13-1", "<html>점검 중</html>");
		service.refresh();
		assertThat(service.getSnapshot()).isSameAs(first);

		// 일부 페이지만 받은 경우 (전체 2개인데 1개만 옴)
		responses.put("13-1", page(2, item("13", "1", "사적1", "127.2", "37.2")));
		service.refresh();
		assertThat(service.getSnapshot()).isSameAs(first);
	}

	@Test
	void etagChangesOnlyWhenDataChanges() {
		Map<String, String> responses = new HashMap<>();
		responses.put("11-1", page(1, item("11", "1", "국보1", "127.0", "37.0")));
		responses.put("12-1", page(1, item("12", "1", "보물1", "127.1", "37.1")));
		responses.put("13-1", page(1, item("13", "1", "사적1", "127.2", "37.2")));
		HeritageLocationService service = new HeritageLocationService(fakeFetcher(responses, new ArrayList<>()));

		service.refresh();
		String etag1 = service.getSnapshot().etag();
		service.refresh();
		assertThat(service.getSnapshot().etag()).isEqualTo(etag1);

		responses.put("11-1", page(1, item("11", "1", "국보1 (명칭 변경)", "127.0", "37.0")));
		service.refresh();
		assertThat(service.getSnapshot().etag()).isNotEqualTo(etag1);
	}

	@Test
	void keepsNatureOutOfTheDefaultList() {
		Map<String, String> responses = baseResponses();
		responses.put("15-1", page(1, item("15", "1", "명승1", "127.3", "37.3")));
		responses.put("16-1", page(2, item("16", "1", "천연기념물1", "127.4", "37.4"),
				item("16", "2", "황새", "0", "0")));
		HeritageLocationService service = new HeritageLocationService(fakeFetcher(responses, new ArrayList<>()));
		service.refresh();

		assertThat(service.getSnapshot().body().items()).extracting(HeritageLocationDto::name)
				.containsExactly("국보1", "보물1", "사적1");
		assertThat(service.getSnapshot().body().totals()).containsOnlyKeys("11", "12", "13");
		assertThat(service.getSnapshotWithNature().body().items()).extracting(HeritageLocationDto::name)
				.containsExactly("국보1", "보물1", "사적1", "명승1", "천연기념물1");
		assertThat(service.getSnapshotWithNature().body().totals()).containsEntry("15", 1).containsEntry("16", 2);
		assertThat(service.getSnapshotWithNature().etag()).isNotEqualTo(service.getSnapshot().etag());
	}

	@Test
	void natureFailureDoesNotBlockTheDefaultList() {
		Map<String, String> responses = baseResponses();
		HeritageLocationService service = new HeritageLocationService(fakeFetcher(responses, new ArrayList<>()));

		// 명승을 한 번도 받지 못했으면 국보·보물·사적만 준다.
		service.refresh();
		assertThat(service.getSnapshotWithNature()).isSameAs(service.getSnapshot()).isNotNull();

		responses.put("15-1", page(1, item("15", "1", "명승1", "127.3", "37.3")));
		responses.put("16-1", page(1, item("16", "1", "천연기념물1", "127.4", "37.4")));
		service.refresh();

		// 그 뒤에 실패하면 이전 명승·천연기념물을 새 국보 목록과 합친다.
		responses.put("16-1", "<html>점검 중</html>");
		responses.put("11-1", page(1, item("11", "1", "국보1 (명칭 변경)", "127.0", "37.0")));
		service.refresh();
		assertThat(service.getSnapshotWithNature().body().items()).extracting(HeritageLocationDto::name)
				.containsExactly("국보1 (명칭 변경)", "보물1", "사적1", "명승1", "천연기념물1");
	}

	private static Map<String, String> baseResponses() {
		Map<String, String> responses = new HashMap<>();
		responses.put("11-1", page(1, item("11", "1", "국보1", "127.0", "37.0")));
		responses.put("12-1", page(1, item("12", "1", "보물1", "127.1", "37.1")));
		responses.put("13-1", page(1, item("13", "1", "사적1", "127.2", "37.2")));
		return responses;
	}

	private static Function<String, String> fakeFetcher(Map<String, String> responses, List<String> requested) {
		return url -> {
			String kind = url.replaceAll(".*ccbaKdcd=(\\d+).*", "$1");
			String pageIndex = url.replaceAll(".*pageIndex=(\\d+).*", "$1");
			String key = kind + "-" + pageIndex;
			requested.add(key);
			return responses.getOrDefault(key, "");
		};
	}
}
