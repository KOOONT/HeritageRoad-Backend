package com.Kooont.HeritageLoad.controller;

import com.Kooont.HeritageLoad.dto.HeritageLocationDto;
import com.Kooont.HeritageLoad.dto.HeritageLocationsResponseDto;
import com.Kooont.HeritageLoad.service.HeritageLocationService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(RoadPageController.class)
class RoadPageControllerTests {

	@Autowired
	private MockMvc mockMvc;

	@MockBean
	private HeritageLocationService locationService;

	private static HeritageLocationService.Snapshot snapshot() {
		HeritageLocationsResponseDto body = new HeritageLocationsResponseDto("2026-12-09T12:00+09:00",
				Map.of("11", 2, "13", 1),
				List.of(new HeritageLocationDto("11", "0000010000000", "11", "서울 숭례문", "국보", "서울", "중구",
								37.559975, 126.975313),
						new HeritageLocationDto("13", "01170000000", "11", "서울 경복궁", "사적", "서울", "종로구",
								37.579617, 126.977041)));
		return new HeritageLocationService.Snapshot(body, "W/\"abc\"");
	}

	@Test
	void appleAppSiteAssociationListsRoadPaths() throws Exception {
		mockMvc.perform(get("/.well-known/apple-app-site-association"))
				.andExpect(status().isOk())
				.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
				.andExpect(jsonPath("$.applinks.details[0].appIDs[0]").value("TZPPZDYCQY.com.kooont.heritageroad"))
				.andExpect(jsonPath("$.applinks.details[0].paths[0]").value("/road"));
	}

	@Test
	void roadPageListsStopsInLinkOrder() throws Exception {
		when(locationService.getSnapshotWithNature()).thenReturn(snapshot());

		String html = mockMvc.perform(get("/road")
						.param("t", "서울 하루 코스")
						.param("ids", "13-01170000000-11,11-0000010000000-11"))
				.andExpect(status().isOk())
				.andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_HTML))
				.andExpect(content().string(containsString("<h1>서울 하루 코스</h1>")))
				.andExpect(content().string(containsString("2곳 · 서울 경복궁 → 서울 숭례문")))
				.andExpect(content().string(containsString(
						"heritage-road://road?t=%EC%84%9C%EC%9A%B8%20%ED%95%98%EB%A3%A8%20%EC%BD%94%EC%8A%A4"
								+ "&amp;ids=13-01170000000-11%2C11-0000010000000-11")))
				.andReturn().getResponse().getContentAsString();

		assertThat(html.indexOf("서울 경복궁</div>")).isLessThan(html.indexOf("서울 숭례문</div>"));
	}

	@Test
	void roadPageEscapesTitle() throws Exception {
		when(locationService.getSnapshotWithNature()).thenReturn(snapshot());

		mockMvc.perform(get("/road").param("t", "<script>alert(1)</script>").param("ids", "11-0000010000000-11"))
				.andExpect(status().isOk())
				.andExpect(content().string(not(containsString("<script>"))))
				.andExpect(content().string(containsString("&lt;script&gt;")));
	}

	@Test
	void roadPageStillRendersBeforeLocationsLoad() throws Exception {
		when(locationService.getSnapshotWithNature()).thenReturn(null);

		mockMvc.perform(get("/road").param("ids", "11-0000010000000-11"))
				.andExpect(status().isOk())
				.andExpect(content().string(containsString("나만의 국보로드")))
				.andExpect(content().string(containsString("앱에서 코스 열기")));
		verify(locationService).refreshAsync();
	}

	@Test
	void parseIdsDropsBadAndDuplicateIdsAndCapsCount() {
		assertThat(RoadPageController.parseIds("11-1-11, bad id ,11-1-11,13-2-11"))
				.containsExactly("11-1-11", "13-2-11");

		StringBuilder many = new StringBuilder();
		for (int i = 0; i < 30; i++) {
			many.append("11-").append(i).append("-11,");
		}
		assertThat(RoadPageController.parseIds(many.toString())).hasSize(RoadPageController.MAX_STOPS);
	}

	@Test
	void cleanTitleTrimsAndFallsBack() {
		assertThat(RoadPageController.cleanTitle(null)).isEqualTo("나만의 국보로드");
		assertThat(RoadPageController.cleanTitle("   ")).isEqualTo("나만의 국보로드");
		assertThat(RoadPageController.cleanTitle("가".repeat(50))).hasSize(RoadPageController.MAX_TITLE_LENGTH);
	}
}
