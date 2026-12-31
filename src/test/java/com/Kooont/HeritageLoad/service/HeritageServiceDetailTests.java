package com.Kooont.HeritageLoad.service;

import com.Kooont.HeritageLoad.dto.HeritageDetailDto;
import com.Kooont.HeritageLoad.dto.HeritageEnglishDto;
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
		final List<String> detailUrls = new ArrayList<>();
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
				detailUrls.add(url);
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

	/** 국가유산청 영어 응답. 주소 앞뒤로 빈 줄이 길게 붙어 온다. */
	private static String english(String name, String content) {
		return """
				<?xml version="1.0" encoding="utf-8"?>
				<result>
					<ccbaKdcd>11</ccbaKdcd>
					<item>
						<ccmaName><![CDATA[National Treasure]]></ccmaName>
						<ccbaMnm1><![CDATA[%s]]></ccbaMnm1>
						<gcodeName><![CDATA[]]></gcodeName>
						<bcodeName><![CDATA[book]]></bcodeName>
						<mcodeName><![CDATA[book]]></mcodeName>
						<scodeName><![CDATA[astronomy]]></scodeName>
						<ccbaQuan><![CDATA[1 structure]]></ccbaQuan>
						<ccbaLcad>

						     <![CDATA[839-1, Inwang-dong, Gyeongju]]>

						</ccbaLcad>
						<ccceName><![CDATA[Silla]]></ccceName>
						<content><![CDATA[%s]]></content>
					</item>
				</result>""".formatted(name, content);
	}

	@Test
	void returnsEnglishDetailAndCachesIt() {
		StubRestTemplate rest = new StubRestTemplate(english("Cheomseongdae Observatory, Gyeongju", "Built in Silla."));
		HeritageService service = new HeritageService(rest, null);
		HeritageEnglishDto detail = service.fetchHeritageEnglishDetail("0000310000000", "11", "37");
		assertThat(detail.getName()).isEqualTo("Cheomseongdae Observatory, Gyeongju");
		assertThat(detail.getContent()).isEqualTo("Built in Silla.");
		assertThat(detail.getAddress()).isEqualTo("839-1, Inwang-dong, Gyeongju");
		assertThat(detail.getCategories()).containsExactly("book", "astronomy");
		assertThat(detail.getAdmin()).isEmpty();

		service.fetchHeritageEnglishDetail("0000310000000", "11", "37");
		assertThat(rest.detailUrls).hasSize(1);
		assertThat(rest.detailUrls.get(0)).contains("lang=en").contains("ccbaAsno=0000310000000");
	}

	@Test
	void returnsEmptyValuesWhenEnglishIsNotReady() {
		StubRestTemplate rest = new StubRestTemplate(english("", ""));
		HeritageEnglishDto detail = new HeritageService(rest, null).fetchHeritageEnglishDetail("1", "11", "11");
		assertThat(detail).isNotNull();
		assertThat(detail.getName()).isEmpty();
		assertThat(detail.getContent()).isEmpty();
	}

	@Test
	void doesNotCacheFailedEnglishResponse() {
		StubRestTemplate rest = new StubRestTemplate("<result></result>");
		HeritageService service = new HeritageService(rest, null);
		assertThat(service.fetchHeritageEnglishDetail("1", "11", "11")).isNull();
		assertThat(service.fetchHeritageEnglishDetail("1", "11", "11")).isNull();
		assertThat(rest.detailCalls).isEqualTo(2);
	}
}
