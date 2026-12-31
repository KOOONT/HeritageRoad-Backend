package com.Kooont.HeritageLoad.controller;

import com.Kooont.HeritageLoad.dto.HeritageDetailDto;
import com.Kooont.HeritageLoad.dto.HeritageEnglishDto;
import com.Kooont.HeritageLoad.dto.HeritageItemDto;
import com.Kooont.HeritageLoad.dto.HeritageResponseDto;
import com.Kooont.HeritageLoad.dto.HeritageSearchFilter;
import com.Kooont.HeritageLoad.dto.RelatedAttractionDto;
import com.Kooont.HeritageLoad.service.HeritageService;
import com.fasterxml.jackson.core.JsonProcessingException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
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

    /** 명승 */
    @GetMapping(value = "/home-random-scenic-list", produces = "application/json")
    public List<HeritageItemDto> getHomeRandomScenicList() {
        return heritageService.fetchHomeRandomScenicItems();
    }

    /** 천연기념물 */
    @GetMapping(value = "/home-random-natural-list", produces = "application/json")
    public List<HeritageItemDto> getHomeRandomNaturalList() {
        return heritageService.fetchHomeRandomNaturalItems();
    }

    // 특정 국보의 상세 정보 제공
    @GetMapping(value ="/heritage-detail/{ccbaAsno}/{ccbaKdcd}/{ccbaCtcd}", produces = "application/json")
    public HeritageDetailDto getHeritageDetail(@PathVariable String ccbaAsno,
                                               @PathVariable String ccbaKdcd,
                                               @PathVariable String ccbaCtcd) {
        return heritageService.fetchHeritageDetailByAsno(ccbaAsno, ccbaKdcd, ccbaCtcd);
    }

    // 특정 국가유산의 영어 정보. 국가유산청에서 받지 못했을 때만 503이고, 영어가 없는 값은 빈 문자열이다.
    @GetMapping(value = "/heritage-detail-english/{ccbaAsno}/{ccbaKdcd}/{ccbaCtcd}", produces = "application/json")
    public ResponseEntity<HeritageEnglishDto> getHeritageEnglishDetail(@PathVariable String ccbaAsno,
                                                                       @PathVariable String ccbaKdcd,
                                                                       @PathVariable String ccbaCtcd) {
        HeritageEnglishDto english = heritageService.fetchHeritageEnglishDetail(ccbaAsno, ccbaKdcd, ccbaCtcd);
        return english == null
                ? ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build()
                : ResponseEntity.ok(english);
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
     * 국가유산청 시대 코드 (ccbaPcd1). 시대별 둘러보기에 쓰는 것만 받는다.
     * 01 선사, 03 구석기, 05 청동기, 07 철기, 09 마한, 10 삼국, 11 고구려, 12 백제, 13 신라, 14 가야,
     * 20 통일신라, 30 고려, 40 조선, 45 대한제국, 50 일제강점기
     */
    static final Set<String> ERA_CODES = Set.of("01", "03", "05", "07", "09", "10", "11", "12", "13", "14", "20",
            "30", "40", "45", "50");
    /** 국보, 보물, 사적, 명승, 천연기념물 */
    static final Set<String> KIND_CODES = Set.of("11", "12", "13", "15", "16");

    /**
     * 이름·지역·시대 검색. 예: /api/heritage-search?q=석탑&region=37&page=1&size=10
     * 시대별 둘러보기: /api/heritage-search?era=30&kind=11 (고려시대 국보)
     * 이름, 지역, 시대 중 하나는 있어야 하고, 종목(kind)은 거기에 더하는 조건이다.
     */
    @GetMapping(value = "/heritage-search", produces = "application/json")
    public HeritageResponseDto searchHeritage(@RequestParam(defaultValue = "1") int page,
                                              @RequestParam(defaultValue = "10") int size,
                                              @RequestParam(required = false) String q,
                                              @RequestParam(required = false) String region,
                                              @RequestParam(required = false) String era,
                                              @RequestParam(required = false) String kind) {
        String query = cleanQuery(q);
        String regionCode = allowed(region, REGION_CODES);
        String eraCode = allowed(era, ERA_CODES);
        if (query.isEmpty() && regionCode.isEmpty() && eraCode.isEmpty()) {
            return new HeritageResponseDto(0, List.of());
        }
        int safePage = Math.min(Math.max(page, 1), MAX_PAGE);
        int safeSize = Math.min(Math.max(size, 1), MAX_PAGE_SIZE);
        return heritageService.fetchHeritageSearch(String.valueOf(safePage), String.valueOf(safeSize),
                new HeritageSearchFilter(query, regionCode, eraCode, allowed(kind, KIND_CODES)));
    }

    /** 허용 목록에 있는 코드만 쓰고, 아니면 빈 값(거르지 않음)으로 본다. */
    static String allowed(String code, Set<String> codes) {
        return code != null && codes.contains(code.trim()) ? code.trim() : "";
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
