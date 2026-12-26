package com.Kooont.HeritageLoad.controller;

import com.Kooont.HeritageLoad.dto.HeritageLocationDto;
import com.Kooont.HeritageLoad.dto.HeritageLocationsResponseDto;
import com.Kooont.HeritageLoad.service.HeritageLocationService;
import com.Kooont.HeritageLoad.service.HeritageService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(HeritageLocationController.class)
class HeritageLocationControllerTests {

	@Autowired
	private MockMvc mockMvc;

	@MockBean
	private HeritageLocationService locationService;

	@MockBean
	private HeritageService heritageService;

	private static HeritageLocationService.Snapshot snapshot() {
		HeritageLocationsResponseDto body = new HeritageLocationsResponseDto("2026-12-06T12:00+09:00",
				Map.of("11", 369),
				List.of(new HeritageLocationDto("11", "0000010000000", "11", "서울 숭례문", "국보", "서울", "중구",
						37.559975, 126.975313)));
		return new HeritageLocationService.Snapshot(body, "W/\"abc123\"");
	}

	@Test
	void locationsReturns503UntilLoaded() throws Exception {
		when(locationService.getSnapshot()).thenReturn(null);

		mockMvc.perform(get("/api/v1/heritage/locations"))
				.andExpect(status().isServiceUnavailable())
				.andExpect(header().string("Retry-After", "30"));
		verify(locationService).refreshAsync();
	}

	@Test
	void locationsReturnsListWithEtag() throws Exception {
		when(locationService.getSnapshot()).thenReturn(snapshot());

		mockMvc.perform(get("/api/v1/heritage/locations"))
				.andExpect(status().isOk())
				.andExpect(header().string("ETag", "W/\"abc123\""))
				.andExpect(jsonPath("$.totals.11").value(369))
				.andExpect(jsonPath("$.items[0].name").value("서울 숭례문"))
				.andExpect(jsonPath("$.items[0].lat").value(37.559975))
				.andExpect(jsonPath("$.items[0].lng").value(126.975313));
	}

	@Test
	void locationsReturns304WhenUnchanged() throws Exception {
		when(locationService.getSnapshot()).thenReturn(snapshot());

		mockMvc.perform(get("/api/v1/heritage/locations").header("If-None-Match", "W/\"abc123\""))
				.andExpect(status().isNotModified());
	}

	@Test
	void natureIsAddedOnlyWhenAsked() throws Exception {
		HeritageLocationsResponseDto body = new HeritageLocationsResponseDto("2026-12-26T12:00+09:00",
				Map.of("11", 369, "15", 143),
				List.of(new HeritageLocationDto("15", "0000010000000", "51", "명주 청학동 소금강", "명승", "강원",
						"강릉시", 37.8, 128.7)));
		when(locationService.getSnapshot()).thenReturn(snapshot());
		when(locationService.getSnapshotWithNature())
				.thenReturn(new HeritageLocationService.Snapshot(body, "W/\"nature\""));

		mockMvc.perform(get("/api/v1/heritage/locations").param("include", "nature"))
				.andExpect(status().isOk())
				.andExpect(header().string("ETag", "W/\"nature\""))
				.andExpect(jsonPath("$.totals.15").value(143));
		mockMvc.perform(get("/api/v1/heritage/locations"))
				.andExpect(header().string("ETag", "W/\"abc123\""))
				.andExpect(jsonPath("$.totals.15").doesNotExist());
	}

	@Test
	void thumbnailsSkipsItemsWithoutImage() throws Exception {
		when(heritageService.fetchThumbnailUrl("0000010000000", "11", "11")).thenReturn("https://img/1");
		when(heritageService.fetchThumbnailUrl("0000020000000", "11", "11")).thenReturn(null);

		mockMvc.perform(get("/api/v1/heritage/thumbnails")
						.param("ids", "11-0000010000000-11,11-0000020000000-11"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$['11-0000010000000-11']").value("https://img/1"))
				.andExpect(jsonPath("$['11-0000020000000-11']").doesNotExist());
	}

	@Test
	void thumbnailsRejectsBadIds() throws Exception {
		mockMvc.perform(get("/api/v1/heritage/thumbnails").param("ids", "11-../etc-11"))
				.andExpect(status().isBadRequest());
		mockMvc.perform(get("/api/v1/heritage/thumbnails").param("ids", ""))
				.andExpect(status().isBadRequest());

		String tooMany = String.join(",", java.util.stream.IntStream.rangeClosed(1, 31)
				.mapToObj(i -> "11-" + i + "-11").toList());
		mockMvc.perform(get("/api/v1/heritage/thumbnails").param("ids", tooMany))
				.andExpect(status().isBadRequest());
		verify(heritageService, never()).fetchThumbnailUrl(any(), any(), any());
	}
}
