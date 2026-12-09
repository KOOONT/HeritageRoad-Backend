package com.Kooont.HeritageLoad.controller;

import com.Kooont.HeritageLoad.dto.HeritageDetailDto;
import com.Kooont.HeritageLoad.dto.HeritageItemDto;
import com.Kooont.HeritageLoad.dto.HeritageResponseDto;
import com.Kooont.HeritageLoad.dto.RelatedAttractionDto;
import com.Kooont.HeritageLoad.service.HeritageService;
import com.fasterxml.jackson.core.JsonProcessingException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.UnsupportedEncodingException;
import java.net.URISyntaxException;
import java.util.List;
import java.util.Map;
import java.util.Set;

@RestController
@RequestMapping("/api")
public class HeritageController {

    private final HeritageService heritageService;

    public HeritageController(HeritageService heritageService) {
        this.heritageService = heritageService;
    }

    // 전체보기 API
    @GetMapping(value = "/home-all-heritage-list/{pageIndex}/{pageUnit}/{ccbaKdcd}", produces = "application/json")
    public HeritageResponseDto getHomeAllHeritageList(@PathVariable String pageIndex,
                                                      @PathVariable String pageUnit,
                                                      @PathVariable String ccbaKdcd) {
        return heritageService.fetchHomeAllHeritageItems(pageIndex, pageUnit, ccbaKdcd);
    }

    // 국보 랜덤 API
    @GetMapping(value = "/home-random-heritage-list", produces = "application/json")
    public List<HeritageItemDto> getHomeRandomHeritageList() {
        return heritageService.fetchHomeRandomHeritageItems();
    }

    @GetMapping(value = "/home-random-treasure-list", produces = "application/json")
    public List<HeritageItemDto> getHomeRandomTreasureList() {
        return heritageService.fetchHomeRandomTreasureItems();
    }

    @GetMapping(value = "/home-random-historic-list", produces = "application/json")
    public List<HeritageItemDto> getHomeRandomHistoricList() {
        return heritageService.fetchHomeRandomHistoricItems();
    }

    // 특정 국보의 상세 정보 제공
    @GetMapping(value ="/heritage-detail/{ccbaAsno}/{ccbaKdcd}/{ccbaCtcd}", produces = "application/json")
    public HeritageDetailDto getHeritageDetail(@PathVariable String ccbaAsno,
                                               @PathVariable String ccbaKdcd,
                                               @PathVariable String ccbaCtcd) {
        return heritageService.fetchHeritageDetailByAsno(ccbaAsno, ccbaKdcd, ccbaCtcd);
    }
    // 연관 관광지
    @GetMapping(value = "/heritage-detail-related-attractions/{mapX}/{mapY}", produces = "application/json")
    public Map<String, List<RelatedAttractionDto>> getHeritageDetailRelatedAttractions(@PathVariable Double mapX,
                                                                                       @PathVariable Double mapY)
            throws UnsupportedEncodingException, URISyntaxException, JsonProcessingException {
        // heritageService 메서드 호출
        Map<String, List<RelatedAttractionDto>> relatedAttractions = heritageService.fetchHeritageDetailRelatedAttractions(mapX, mapY);

        // 반환
        return relatedAttractions; // Map 형태로 반환
    }

    @GetMapping(value = "/heritage-detail-related-attractions-area/{maxCount}/{areaCode}/{sigunguCode:.+}", produces = "application/json")
    public Map<String, List<RelatedAttractionDto>> getHeritageDetailRelatedAttractions(@PathVariable Integer maxCount,
                                                                                       @PathVariable String areaCode,
                                                                                       @PathVariable(value = "sigunguCode", required = false) String sigunguCode)
            throws UnsupportedEncodingException, URISyntaxException, JsonProcessingException {
        System.out.println(sigunguCode);


        if (sigunguCode == null || sigunguCode.isEmpty()) {
            // sigunguCode가 없는 경우 처리 로직
            sigunguCode = "";  // 필요에 따라 디폴트 값을 지정
        }

        // heritageService 메서드 호출
        Map<String, List<RelatedAttractionDto>> relatedAttractions = heritageService.fetchHeritageDetailRelatedAttractionsArea(maxCount, areaCode, sigunguCode);

        // 반환
        return relatedAttractions; // Map 형태로 반환
    }

    // 검색
    @GetMapping(value ="/heritage-search/{pageIndex}/{pageUnit}/{ccbaMnm1}", produces = "application/json")
    public HeritageResponseDto getHeritageSearch(@PathVariable String pageIndex,
                                                   @PathVariable String pageUnit,
                                                    @PathVariable String ccbaMnm1) {
        return heritageService.fetchHeritageSearch(pageIndex, pageUnit, ccbaMnm1);
    }

    /** 국가유산청 시도 코드. 강원(32·51)과 전남광주(24·36·52)는 옛 코드와 새 코드가 함께 쓰인다. */
    static final Set<String> REGION_CODES = Set.of("11", "21", "22", "23", "24", "25", "26", "31", "32", "33", "34",
            "35", "36", "37", "38", "45", "50", "51", "52");
    static final int MAX_QUERY_LENGTH = 40;
    static final int MAX_PAGE_SIZE = 30;
    static final int MAX_PAGE = 500;

    /**
     * 이름 + 지역 검색. 예: /api/heritage-search?q=석탑&region=37&page=1&size=10
     * 지역만 고르면 그 지역 전체를, 이름만 주면 예전 검색과 같은 결과를 돌려준다.
     */
    @GetMapping(value = "/heritage-search", produces = "application/json")
    public HeritageResponseDto searchHeritage(@RequestParam(defaultValue = "1") int page,
                                              @RequestParam(defaultValue = "10") int size,
                                              @RequestParam(required = false) String q,
                                              @RequestParam(required = false) String region) {
        String query = cleanQuery(q);
        String regionCode = region != null && REGION_CODES.contains(region.trim()) ? region.trim() : "";
        if (query.isEmpty() && regionCode.isEmpty()) {
            return new HeritageResponseDto(0, List.of());
        }
        int safePage = Math.min(Math.max(page, 1), MAX_PAGE);
        int safeSize = Math.min(Math.max(size, 1), MAX_PAGE_SIZE);
        return heritageService.fetchHeritageSearch(String.valueOf(safePage), String.valueOf(safeSize), query,
                regionCode);
    }

    static String cleanQuery(String q) {
        if (q == null) {
            return "";
        }
        String cleaned = q.replaceAll("\\p{Cntrl}", "").trim().replaceAll("\\s+", " ");
        return cleaned.codePointCount(0, cleaned.length()) > MAX_QUERY_LENGTH
                ? cleaned.substring(0, cleaned.offsetByCodePoints(0, MAX_QUERY_LENGTH)).trim()
                : cleaned;
    }
}
