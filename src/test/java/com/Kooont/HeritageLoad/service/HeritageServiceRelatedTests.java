package com.Kooont.HeritageLoad.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** 주변 관광지 조회에 쓰는 법정동 코드 매칭과 TourAPI 응답 판별 로직 테스트 (실제 ldongCode2 응답 기준). */
class HeritageServiceRelatedTests {

	private static final Map<String, String> REGIONS = new LinkedHashMap<>();
	static {
		REGIONS.put("서울특별시", "11");
		REGIONS.put("전남광주통합특별시", "12");
		REGIONS.put("부산광역시", "26");
		REGIONS.put("대전광역시", "30");
		REGIONS.put("경기도", "41");
		REGIONS.put("충청북도", "43");
		REGIONS.put("경상남도", "48");
		REGIONS.put("제주특별자치도", "50");
		REGIONS.put("강원특별자치도", "51");
		REGIONS.put("세종특별자치시", "36110");
	}

	@Test
	void findsRegionByShortName() {
		assertThat(HeritageService.findLDongRegionCode(REGIONS, "서울")).isEqualTo("11");
		assertThat(HeritageService.findLDongRegionCode(REGIONS, "경기")).isEqualTo("41");
		assertThat(HeritageService.findLDongRegionCode(REGIONS, "충북")).isEqualTo("43");
		assertThat(HeritageService.findLDongRegionCode(REGIONS, "경남")).isEqualTo("48");
		assertThat(HeritageService.findLDongRegionCode(REGIONS, "강원")).isEqualTo("51");
		assertThat(HeritageService.findLDongRegionCode(REGIONS, "세종")).isEqualTo("36110");
	}

	@Test
	void findsDaejeon() {
		// 예전에는 "대전" 매핑이 없어 대전광역시를 찾지 못했다.
		assertThat(HeritageService.findLDongRegionCode(REGIONS, "대전")).isEqualTo("30");
	}

	@Test
	void findsMergedRegionForGwangjuAndJeonnam() {
		assertThat(HeritageService.findLDongRegionCode(REGIONS, "광주")).isEqualTo("12");
		assertThat(HeritageService.findLDongRegionCode(REGIONS, "전남")).isEqualTo("12");
	}

	@Test
	void returnsNullForUnknownRegion() {
		assertThat(HeritageService.findLDongRegionCode(REGIONS, "전국일원")).isNull();
		assertThat(HeritageService.findLDongRegionCode(Map.of(), "서울")).isNull();
	}

	@Test
	void findsSignguByExactName() {
		Map<String, String> seoul = new LinkedHashMap<>();
		seoul.put("종로구", "110");
		seoul.put("용산구", "170");
		assertThat(HeritageService.findLDongSignguCode(seoul, "용산구")).isEqualTo("170");
		assertThat(HeritageService.findLDongSignguCode(seoul, "없는구")).isNull();
	}

	@Test
	void prefersChildDistrictForCityWithDistricts() {
		Map<String, String> gyeonggi = new LinkedHashMap<>();
		gyeonggi.put("수원시", "110");
		gyeonggi.put("수원시 장안구", "111");
		gyeonggi.put("수원시 권선구", "113");
		gyeonggi.put("광명시", "210");
		gyeonggi.put("광주시", "610");
		// 수원시(110)로는 조회 결과가 0건이라 하위 구 코드를 써야 한다.
		assertThat(HeritageService.findLDongSignguCode(gyeonggi, "수원시")).isEqualTo("111");
		assertThat(HeritageService.findLDongSignguCode(gyeonggi, "광주시")).isEqualTo("610");
	}

	@Test
	void detectsTourApiSuccessAndErrors() throws Exception {
		ObjectMapper mapper = new ObjectMapper();
		JsonNode ok = mapper.readTree("{\"response\":{\"header\":{\"resultCode\":\"0000\",\"resultMsg\":\"OK\"}}}");
		JsonNode keyError = mapper.readTree("{\"OpenAPI_ServiceResponse\":{\"cmmMsgHeader\":"
				+ "{\"errMsg\":\"SERVICE_KEY_IS_NOT_REGISTERED_ERROR\",\"returnReasonCode\":\"30\"}}}");
		JsonNode headerError = mapper.readTree("{\"response\":{\"header\":{\"resultCode\":\"10\",\"resultMsg\":\"INVALID\"}}}");
		JsonNode flatError = mapper.readTree("{\"resultCode\":\"22\",\"resultMsg\":\"LIMITED\"}");

		assertThat(HeritageService.isTourApiSuccess(ok, "test")).isTrue();
		assertThat(HeritageService.isTourApiSuccess(keyError, "test")).isFalse();
		assertThat(HeritageService.isTourApiSuccess(headerError, "test")).isFalse();
		assertThat(HeritageService.isTourApiSuccess(flatError, "test")).isFalse();
	}

	@Test
	void redactsServiceKeyInLogMessages() {
		String message = "I/O error on GET request for \"https://apis.data.go.kr/x?serviceKey=abc%2Bdef%3D%3D&numOfRows=10\"";
		assertThat(HeritageService.redactServiceKey(message))
				.contains("serviceKey=***&numOfRows=10")
				.doesNotContain("abc");
	}
}
