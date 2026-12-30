package com.Kooont.HeritageLoad.service;

import com.Kooont.HeritageLoad.dto.HeritageDetailDto;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestTemplate;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** 상세 정보에서 좌표가 없는 국가유산을 다루는 로직 테스트 (국가유산청 실제 응답 형식). */
class HeritageServiceDetailTests {

	/** 국가유산청 상세는 정해 둔 XML로, 카카오 주소 검색은 실제처럼 빈 주소에 400으로 답한다. */
	private static class StubRestTemplate extends RestTemplate {
		private final String detailXml;
		final List<String> kakaoUrls = new ArrayList<>();
		int detailCalls;

		StubRestTemplate(String detailXml) {
			this.detailXml = detailXml;
		}

		@Override
		public <T> ResponseEntity<T> exchange(String url, HttpMethod method, HttpEntity<?> entity, Class<T> type,
				Object... variables) {
			String body = "<result></result>";
			if (url.contains("dapi.kakao.com")) {
				kakaoUrls.add(url);
				if (url.substring(url.indexOf("query=") + 6).isBlank()) {
					throw new HttpClientErrorException(HttpStatus.BAD_REQUEST);
				}
				body = "{\"documents\":[{\"x\":\"129.2190\",\"y\":\"35.8347\"}]}";
			} else if (url.contains("SearchKindOpenapiDt")) {
				detailCalls++;
				body = detailXml;
			}
			return ResponseEntity.ok(type.cast(body));
		}
	}

	private static String detail(String name, String address) {
		return """
				<?xml version="1.0" encoding="utf-8"?>
				<result>
					<ccbaKdcd>16</ccbaKdcd>
					<ccbaAsno>0004490000000</ccbaAsno>
					<ccbaCtcd>ZZ</ccbaCtcd>
					<longitude>0</longitude>
					<latitude>0</latitude>
					<item>
						<ccbaMnm1><![CDATA[%s]]></ccbaMnm1>
						<ccbaLcad>
						%s</ccbaLcad>
					</item>
				</result>""".formatted(name, address);
	}

	private static HeritageDetailDto fetch(StubRestTemplate rest) {
		return new HeritageService(rest, null).fetchHeritageDetailByAsno("0004490000000", "16", "ZZ");
	}

	@Test
	void returnsDetailWithoutLocationWhenAddressIsEmpty() {
		StubRestTemplate rest = new StubRestTemplate(detail("호사도요", ""));
		HeritageDetailDto detail = fetch(rest);
		assertThat(detail).isNotNull();
		assertThat(detail.getCcbaMnm1()).isEqualTo("호사도요");
		assertThat(detail.getLongitude()).isZero();
		assertThat(rest.kakaoUrls).isEmpty();
	}

	@Test
	void findsLocationByAddressWhenCoordinatesAreMissing() {
		StubRestTemplate rest = new StubRestTemplate(detail("경주 첨성대", "경북 경주시 인왕동 839-1"));
		HeritageDetailDto detail = fetch(rest);
		assertThat(rest.kakaoUrls).hasSize(1);
		assertThat(detail.getLongitude()).isEqualTo(129.2190);
		assertThat(detail.getLatitude()).isEqualTo(35.8347);
	}

	@Test
	void doesNotCacheEmptyResponse() {
		StubRestTemplate rest = new StubRestTemplate("<result></result>");
		HeritageService service = new HeritageService(rest, null);
		assertThat(service.fetchHeritageDetailByAsno("1", "16", "ZZ")).isNull();
		assertThat(service.fetchHeritageDetailByAsno("1", "16", "ZZ")).isNull();
		assertThat(rest.detailCalls).isEqualTo(2);
	}
}
