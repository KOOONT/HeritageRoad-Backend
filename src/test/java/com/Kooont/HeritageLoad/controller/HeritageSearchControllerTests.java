package com.Kooont.HeritageLoad.controller;

import com.Kooont.HeritageLoad.dto.HeritageItemDto;
import com.Kooont.HeritageLoad.dto.HeritageResponseDto;
import com.Kooont.HeritageLoad.dto.HeritageSearchFilter;
import com.Kooont.HeritageLoad.service.HeritageService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(HeritageController.class)
class HeritageSearchControllerTests {

	@Autowired
	private MockMvc mockMvc;

	@MockBean
	private HeritageService heritageService;

	private static HeritageResponseDto result() {
		HeritageItemDto item = new HeritageItemDto();
		item.setCcbaMnm1("경주 불국사 삼층석탑");
		return new HeritageResponseDto(1, List.of(item));
	}

	@Test
	void searchesByNameAndRegion() throws Exception {
		when(heritageService.fetchHeritageSearch("1", "10", HeritageSearchFilter.of("석탑", "37"))).thenReturn(result());

		mockMvc.perform(get("/api/heritage-search").param("q", "석탑").param("region", "37"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.totalCnt").value(1))
				.andExpect(jsonPath("$.heritageItems[0].ccbaMnm1").value("경주 불국사 삼층석탑"));
	}

	@Test
	void searchesByRegionOnly() throws Exception {
		when(heritageService.fetchHeritageSearch("2", "10", HeritageSearchFilter.of("", "11"))).thenReturn(result());

		mockMvc.perform(get("/api/heritage-search").param("region", "11").param("page", "2"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.totalCnt").value(1));
	}

	@Test
	void ignoresUnknownRegion() throws Exception {
		when(heritageService.fetchHeritageSearch("1", "10", HeritageSearchFilter.of("석탑", ""))).thenReturn(result());

		mockMvc.perform(get("/api/heritage-search").param("q", "석탑").param("region", "99&x=1"))
				.andExpect(status().isOk());
		verify(heritageService).fetchHeritageSearch("1", "10", HeritageSearchFilter.of("석탑", ""));
	}

	@Test
	void returnsEmptyWithoutQueryOrRegion() throws Exception {
		mockMvc.perform(get("/api/heritage-search").param("q", "   "))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.totalCnt").value(0))
				.andExpect(jsonPath("$.heritageItems").isEmpty());
		verify(heritageService, never()).fetchHeritageSearch(anyString(), anyString(), any(HeritageSearchFilter.class));
	}

	@Test
	void clampsPageAndSize() throws Exception {
		when(heritageService.fetchHeritageSearch("500", "30", HeritageSearchFilter.of("탑", ""))).thenReturn(result());

		mockMvc.perform(get("/api/heritage-search").param("q", "탑").param("page", "99999").param("size", "1000"))
				.andExpect(status().isOk());
		verify(heritageService).fetchHeritageSearch("500", "30", HeritageSearchFilter.of("탑", ""));
	}

	@Test
	void browsesByEraAndKind() throws Exception {
		when(heritageService.fetchHeritageSearch("1", "10", new HeritageSearchFilter("", "", "30", "11")))
				.thenReturn(result());

		mockMvc.perform(get("/api/heritage-search").param("era", "30").param("kind", "11"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.totalCnt").value(1));
	}

	@Test
	void ignoresUnknownEraAndKind() throws Exception {
		mockMvc.perform(get("/api/heritage-search").param("era", "99").param("kind", "11"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.totalCnt").value(0));
		verify(heritageService, never()).fetchHeritageSearch(anyString(), anyString(), any(HeritageSearchFilter.class));

		when(heritageService.fetchHeritageSearch("1", "10", new HeritageSearchFilter("", "", "40", "")))
				.thenReturn(result());
		mockMvc.perform(get("/api/heritage-search").param("era", "40").param("kind", "79"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.totalCnt").value(1));
	}

	@Test
	void cleansQuery() {
		assertThat(HeritageController.cleanQuery("  경북\u0000  석탑 ")).isEqualTo("경북 석탑");
		assertThat(HeritageController.cleanQuery(null)).isEmpty();
		assertThat(HeritageController.cleanQuery("가".repeat(100))).hasSize(HeritageController.MAX_QUERY_LENGTH);
	}
}
