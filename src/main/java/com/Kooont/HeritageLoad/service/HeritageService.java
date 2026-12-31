package com.Kooont.HeritageLoad.service;

import com.Kooont.HeritageLoad.dto.*;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.StringReader;
import java.io.UnsupportedEncodingException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@Service
public class HeritageService {
    private final RestTemplate restTemplate;
    private final ImageProxyService imageProxyService;

    @Value("${data-key}")
    private String data_key;

    @Value("${kakao-api-key}")
    private String kakaoApiKey;

    private String BASE_URL = "https://apis.data.go.kr/B551011/KorService2/locationBasedList2";

    private static final int DETAIL_FETCH_THREADS = 4;
    private static final int CACHE_MAX_ENTRIES = 500;
    private static final long DETAIL_CACHE_TTL_MILLIS = 24L * 60 * 60 * 1000;
    private static final long HOME_CACHE_TTL_MILLIS = 10L * 60 * 1000;
    private static final long LIST_CACHE_TTL_MILLIS = 6L * 60 * 60 * 1000;
    private static final long SEARCH_CACHE_TTL_MILLIS = 30L * 60 * 1000;
    private static final long RELATED_CACHE_TTL_MILLIS = 60L * 60 * 1000;
    private static final int RELATED_RECOMMENDATION_MAX_COUNT = 10;
    private static final int THUMBNAIL_IMAGE_WIDTH = 360;
    private static final int DETAIL_IMAGE_WIDTH = 720;
    private static final int DETAIL_GALLERY_IMAGE_WIDTH = 900;
    private static final int HOME_RECOMMENDATION_COUNT = 10;
    private static final int HOME_RANDOM_FETCH_ATTEMPTS = 5;

    private final ConcurrentHashMap<String, CacheEntry<HeritageDetailDto>> detailCache = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, CacheEntry<HeritageDetailDto>> simpleDetailCache = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, CacheEntry<HeritageEnglishDto>> englishDetailCache = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, CacheEntry<List<HeritageItemDto>>> heritageItemListCache = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, CacheEntry<HeritageResponseDto>> heritageResponseCache = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, CacheEntry<Map<String, List<RelatedAttractionDto>>>> relatedAttractionCache = new ConcurrentHashMap<>();
    // 법정동 코드 목록(시도 / 시군구). 거의 바뀌지 않으므로 하루 단위로 캐시한다.
    private final ConcurrentHashMap<String, CacheEntry<Map<String, String>>> lDongCodeCache = new ConcurrentHashMap<>();
    private static final long LDONG_CODE_CACHE_TTL_MILLIS = 24L * 60 * 60 * 1000;

    private static final Logger logger = LoggerFactory.getLogger(HeritageService.class);

    public HeritageService(RestTemplate restTemplate, ImageProxyService imageProxyService) {
        this.restTemplate = restTemplate;
        this.imageProxyService = imageProxyService;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void warmHomeCaches() {
        CompletableFuture.runAsync(() -> {
            try {
                warmHomeImages(fetchHomeRandomHeritageItems());
                warmHomeImages(fetchHomeRandomTreasureItems());
                warmHomeImages(fetchHomeRandomHistoricItems());
                warmHomeImages(fetchHomeRandomScenicItems());
                warmHomeImages(fetchHomeRandomNaturalItems());
                fetchHomeAllHeritageItems("1", "10", "11");
            } catch (Exception e) {
                logger.warn("Failed to warm heritage home caches", e);
            }
        });
    }

    private void warmHomeImages(List<HeritageItemDto> items) {
        imageProxyService.warmImages(
                items.stream().map(HeritageItemDto::getImageUrl).filter(this::hasText).collect(Collectors.toList()),
                THUMBNAIL_IMAGE_WIDTH,
                4);
    }

    // ccbaCtcd에 맞는 국보 리스트를 가져오는 메서드
    public List<HeritageItemDto> fetchHeritageItemsByCtcd(String ccbaCtcd) {
        return getOrLoad(heritageItemListCache, cacheKey("ctcd-enriched", ccbaCtcd), LIST_CACHE_TTL_MILLIS,
                () -> loadHeritageItemsByCtcd(ccbaCtcd, true), this::hasItems);
    }

    public List<HeritageItemDto> fetchHeritageItemsSummaryByCtcd(String ccbaCtcd) {
        return getOrLoad(heritageItemListCache, cacheKey("ctcd-summary", ccbaCtcd), LIST_CACHE_TTL_MILLIS,
                () -> loadHeritageItemsByCtcd(ccbaCtcd, false), this::hasItems);
    }

    private List<HeritageItemDto> loadHeritageItemsByCtcd(String ccbaCtcd, boolean enrichDetails) {
        logger.debug("fetchHeritageItemsByCtcd for ccbaCtcd: {}", ccbaCtcd);

        // API 요청을 통해 지역에 해당하는 국보 데이터를 가져옴
        String url = "https://www.khs.go.kr/cha/SearchKindOpenapiList.do?pageUnit=100&ccbaCncl=N&ccbaKdcd=11&ccbaCtcd="
                + ccbaCtcd;
        String xmlData = getXmlFromUrl(url);
        List<HeritageItemDto> heritageItems = parseHeritageXml(xmlData);
        if (!enrichDetails) {
            return heritageItems;
        }

        // 필터링: 이미지 URL이 필요한 국보만 추출
        List<HeritageItemDto> itemsToFetchDetails = heritageItems.stream()
                .filter(item -> item.getCcbaAsno() != null && !item.getCcbaAsno().isEmpty())
                .collect(Collectors.toList());

        // 병렬 처리용 Executor 생성 (최대 10개의 스레드를 사용해 병렬 처리)
        Executor executor = Executors.newFixedThreadPool(DETAIL_FETCH_THREADS);

        // 각 항목에 대해 비동기로 상세 정보 가져오기 및 이미지 URL 설정
        List<CompletableFuture<Void>> futures = itemsToFetchDetails.stream()
                .map(item -> CompletableFuture.runAsync(() -> {
                    try {
                        HeritageDetailDto detail = fetchHeritageSimpleDetailByAsno(item.getCcbaAsno(),
                                item.getCcbaKdcd(), item.getCcbaCtcd());
                        applySimpleDetailToItem(item, detail, false);
                    } catch (Exception e) {
                        logger.error("Error fetching details for ccbaAsno: {}", item.getCcbaAsno(), e);
                    }
                }, executor))
                .collect(Collectors.toList());

        // 모든 비동기 작업이 완료될 때까지 대기
        CompletableFuture.allOf(futures.toArray(new CompletableFuture[0])).join();

        // Executor 종료
        ((ExecutorService) executor).shutdown();

        return heritageItems;
    }

    // 랜덤으로 10개의 국보 리스트 가져오기
    public List<HeritageItemDto> fetchHomeRandomHeritageItems() {
        return getOrLoad(heritageItemListCache, "home-random-heritage", HOME_CACHE_TTL_MILLIS,
                this::loadHomeRandomHeritageItems, this::hasItems);
    }

    private List<HeritageItemDto> loadHomeRandomHeritageItems() {
        logger.debug("fetchHomeRandomHeritageItems");

        // 총 359개의 데이터가 있을 때 페이지당 10개라면 총 36 페이지
        return loadHomeRandomImageItems("11", 36);
    }

    // 랜덤으로 10개의 보물 리스트 가져오기
    public List<HeritageItemDto> fetchHomeRandomTreasureItems() {
        return getOrLoad(heritageItemListCache, "home-random-treasure", HOME_CACHE_TTL_MILLIS,
                this::loadHomeRandomTreasureItems, this::hasItems);
    }

    private List<HeritageItemDto> loadHomeRandomTreasureItems() {
        logger.debug("fetchHomeRandomTreasureItems");

        // 총 359개의 데이터가 있을 때 페이지당 10개라면 총 36 페이지
        return loadHomeRandomImageItems("12", 242);
    }

    // 랜덤으로 10개의 사적 리스트 가져오기
    public List<HeritageItemDto> fetchHomeRandomHistoricItems() {
        return getOrLoad(heritageItemListCache, "home-random-historic", HOME_CACHE_TTL_MILLIS,
                this::loadHomeRandomHistoricItems, this::hasItems);
    }

    private List<HeritageItemDto> loadHomeRandomHistoricItems() {
        logger.debug("fetchHomeRandomHistoricItems");

        // 총 359개의 데이터가 있을 때 페이지당 10개라면 총 36 페이지
        return loadHomeRandomImageItems("13", 57);
    }

    // 랜덤으로 10개의 명승 리스트 가져오기
    public List<HeritageItemDto> fetchHomeRandomScenicItems() {
        // 143개, 페이지당 10개라면 15 페이지
        return getOrLoad(heritageItemListCache, "home-random-scenic", HOME_CACHE_TTL_MILLIS,
                () -> loadHomeRandomImageItems("15", 15), this::hasItems);
    }

    // 랜덤으로 10개의 천연기념물 리스트 가져오기
    public List<HeritageItemDto> fetchHomeRandomNaturalItems() {
        // 496개, 페이지당 10개라면 50 페이지
        return getOrLoad(heritageItemListCache, "home-random-natural", HOME_CACHE_TTL_MILLIS,
                () -> loadHomeRandomImageItems("16", 50), this::hasItems);
    }

    private List<HeritageItemDto> loadHomeRandomImageItems(String ccbaKdcd, int totalPages) {
        Random random = new Random();
        Map<String, HeritageItemDto> imageItemsByKey = new LinkedHashMap<>();

        for (int attempt = 0; attempt < HOME_RANDOM_FETCH_ATTEMPTS
                && imageItemsByKey.size() < HOME_RECOMMENDATION_COUNT; attempt++) {
            int randomPage = random.nextInt(totalPages) + 1;
            String url = "https://www.khs.go.kr/cha/SearchKindOpenapiList.do?pageUnit=10&pageIndex=" + randomPage
                    + "&ccbaCncl=N&ccbaKdcd=" + ccbaKdcd;
            List<HeritageItemDto> pageItems = parseHeritageXml(getXmlFromUrl(url));
            Collections.shuffle(pageItems);
            enrichHomeItems(pageItems);

            pageItems.stream()
                    .filter(item -> hasText(item.getImageUrl()))
                    .forEach(item -> imageItemsByKey.putIfAbsent(cacheKey(
                            item.getCcbaAsno(), item.getCcbaKdcd(), item.getCcbaCtcd()), item));
        }

        return imageItemsByKey.values().stream()
                .limit(HOME_RECOMMENDATION_COUNT)
                .collect(Collectors.toList());
    }

    private void enrichHomeItems(List<HeritageItemDto> items) {
        if (items == null || items.isEmpty()) {
            return;
        }

        Executor executor = Executors.newFixedThreadPool(DETAIL_FETCH_THREADS);
        List<CompletableFuture<Void>> futures = items.stream()
                .map(item -> CompletableFuture.runAsync(() -> {
                    HeritageDetailDto detail = fetchHeritageSimpleDetailByAsno(item.getCcbaAsno(), item.getCcbaKdcd(),
                            item.getCcbaCtcd());
                    applySimpleDetailToItem(item, detail, false);
                }, executor))
                .collect(Collectors.toList());

        CompletableFuture.allOf(futures.toArray(new CompletableFuture[0])).join();
        ((ExecutorService) executor).shutdown();
    }

    // 검색하기
    public HeritageResponseDto fetchHeritageSearch(String pageIndex, String pageUnit, String ccbaMnm1) {
        return fetchHeritageSearch(pageIndex, pageUnit, ccbaMnm1, null);
    }

    /**
     * 이름과 지역(시도 코드)으로 검색한다. 둘 중 하나만 있어도 된다.
     * 지역만 주면 그 지역의 국가유산 전체를 보여준다.
     */
    public HeritageResponseDto fetchHeritageSearch(String pageIndex, String pageUnit, String ccbaMnm1, String ccbaCtcd) {
        return fetchHeritageSearch(pageIndex, pageUnit, HeritageSearchFilter.of(ccbaMnm1, ccbaCtcd));
    }

    /** 이름·지역·시대·종목으로 검색한다. 빈 조건은 거르지 않는다. */
    public HeritageResponseDto fetchHeritageSearch(String pageIndex, String pageUnit, HeritageSearchFilter filter) {
        return getOrLoad(heritageResponseCache,
                cacheKey("search", pageIndex, pageUnit, filter.name(), filter.region(), filter.era(), filter.kind()),
                SEARCH_CACHE_TTL_MILLIS, () -> loadHeritageSearch(pageIndex, pageUnit, filter),
                this::hasResponseItems);
    }

    private HeritageResponseDto loadHeritageSearch(String pageIndex, String pageUnit, HeritageSearchFilter filter) {
        // 1. 국가유산 목록 (검색어는 한글이므로 인코딩해서 넘긴다)
        UriComponentsBuilder builder = UriComponentsBuilder
                .fromHttpUrl("https://www.khs.go.kr/cha/SearchKindOpenapiList.do")
                .queryParam("pageIndex", pageIndex)
                .queryParam("pageUnit", pageUnit)
                .queryParam("ccbaCncl", "N");
        if (!filter.name().isEmpty()) {
            builder.queryParam("ccbaMnm1", filter.name());
        }
        if (!filter.region().isEmpty()) {
            builder.queryParam("ccbaCtcd", filter.region());
        }
        if (!filter.era().isEmpty()) {
            builder.queryParam("ccbaPcd1", filter.era());
        }
        if (!filter.kind().isEmpty()) {
            builder.queryParam("ccbaKdcd", filter.kind());
        }
        String xmlData = restTemplate.getForObject(builder.encode().build().toUri(), String.class);

        int totalCnt = parseTotalCntFromXml(xmlData);

        // 2. XML 데이터를 파싱하여 HeritageItemDto 리스트로 변환
        List<HeritageItemDto> heritageItems = parseHeritageXml(xmlData);

        // 3. 필터링: ccbaAsno가 존재하는 항목만 추출
        List<HeritageItemDto> itemsToFetchDetails = heritageItems.stream()
                .filter(item -> item.getCcbaAsno() != null && !item.getCcbaAsno().isEmpty())
                .collect(Collectors.toList());

        // 4. 병렬 처리용 Executor 생성 (최대 10개의 스레드를 사용해 병렬 처리)
        Executor executor = Executors.newFixedThreadPool(DETAIL_FETCH_THREADS);

        // 5. 각 항목에 대해 비동기로 상세 정보 가져오기 및 이미지 URL 설정
        List<CompletableFuture<Void>> futures = itemsToFetchDetails.stream()
                .map(item -> CompletableFuture.runAsync(() -> {
                    try {
                        // 6. 상세 정보 가져오기
                        HeritageDetailDto detail = fetchHeritageSimpleDetailByAsno(item.getCcbaAsno(),
                                item.getCcbaKdcd(), item.getCcbaCtcd());
                        applySimpleDetailToItem(item, detail, false);
                    } catch (Exception e) {
                        // 에러 발생 시 로그 출력
                        logger.error("Error fetching details for ccbaAsno: {}", item.getCcbaAsno(), e);
                    }
                }, executor))
                .collect(Collectors.toList());

        // 8. 모든 비동기 작업이 완료될 때까지 대기
        CompletableFuture.allOf(futures.toArray(new CompletableFuture[0])).join();

        // 9. Executor 종료
        ((ExecutorService) executor).shutdown();

        // 10. 필터링된 항목 반환 (이미지 URL이 있는 항목만 반환 가능하도록 할 수도 있음)
        return new HeritageResponseDto(totalCnt, heritageItems);
    }

    // 국보의 상세 정보를 ccbaAsno로 요청하여 가져오기
    public HeritageDetailDto fetchHeritageDetailByAsno(String ccbaAsno, String ccbaKdcd, String ccbaCtcd) {
        return getOrLoad(detailCache, cacheKey("detail", ccbaAsno, ccbaKdcd, ccbaCtcd), DETAIL_CACHE_TTL_MILLIS,
                () -> loadHeritageDetailByAsno(ccbaAsno, ccbaKdcd, ccbaCtcd), Objects::nonNull);
    }

    /**
     * 국가유산청의 영어 상세 정보. 이름이나 설명이 아직 영어로 없는 곳은 그 값이 비어 있다.
     * 국가유산청에서 답을 받지 못하면 null이고, 캐시에 남기지 않는다.
     */
    public HeritageEnglishDto fetchHeritageEnglishDetail(String ccbaAsno, String ccbaKdcd, String ccbaCtcd) {
        return getOrLoad(englishDetailCache, cacheKey("english-detail", ccbaAsno, ccbaKdcd, ccbaCtcd),
                DETAIL_CACHE_TTL_MILLIS, () -> loadHeritageEnglishDetail(ccbaAsno, ccbaKdcd, ccbaCtcd),
                Objects::nonNull);
    }

    private HeritageEnglishDto loadHeritageEnglishDetail(String ccbaAsno, String ccbaKdcd, String ccbaCtcd) {
        String xmlData = getXmlFromUrl("https://www.khs.go.kr/cha/SearchKindOpenapiDt.do?lang=en&ccbaKdcd="
                + ccbaKdcd + "&ccbaAsno=" + ccbaAsno + "&ccbaCtcd=" + ccbaCtcd);
        if (!hasText(xmlData)) {
            return null;
        }
        HeritageDetailDto detail = parseHeritageDetailXml(xmlData);
        // 이름과 설명이 비어 있어도 종목은 늘 온다. 종목도 없으면 제대로 된 응답이 아니다.
        if (!hasText(detail.getCcmaName())) {
            return null;
        }

        HeritageEnglishDto english = new HeritageEnglishDto();
        english.setName(trimToEmpty(detail.getCcbaMnm1()));
        english.setContent(trimToEmpty(detail.getContent()));
        english.setAddress(trimToEmpty(detail.getCcbaLcad()));
        english.setEra(trimToEmpty(detail.getCcceName()));
        english.setQuantity(trimToEmpty(detail.getCcbaQuan()));
        english.setAdmin(trimToEmpty(detail.getCcbaAdmin()));
        english.setCategories(Stream.of(detail.getGcodeName(), detail.getBcodeName(), detail.getMcodeName(),
                        detail.getScodeName())
                .map(this::trimToEmpty)
                .filter(this::hasText)
                .distinct()
                .toList());
        return english;
    }

    private String trimToEmpty(String value) {
        return value == null ? "" : value.trim();
    }

    private HeritageDetailDto loadHeritageDetailByAsno(String ccbaAsno, String ccbaKdcd, String ccbaCtcd) {
        logger.debug("fetchHeritageDetailByAsno: ccbaAsno={}", ccbaAsno);

        try {
            // XML 데이터를 가져오기 위한 URL 구성
            // 상세 정보 데이터 가져오기
            String detailUrl = "https://www.khs.go.kr/cha/SearchKindOpenapiDt.do?ccbaKdcd="
                    + ccbaKdcd + "&ccbaAsno=" + ccbaAsno + "&ccbaCtcd=" + ccbaCtcd;

            // XML 데이터를 String으로 가져옴
            String xmlData = getXmlFromUrl(detailUrl);
            HeritageDetailDto detail = parseHeritageDetailXml(xmlData);

            if (!hasUsefulDetail(detail)) {
                return null; // 빈 응답을 캐시에 남기지 않는다.
            }

            // 사는 곳이 정해지지 않은 동물 등은 주소가 비어 있다. 빈 주소로 좌표를 찾으면 오류가 나므로 좌표 없이 보여준다.
            if (detail.getLongitude() == 0 && hasText(detail.getCcbaLcad())) {
                logger.debug("Longitude is 0 for ccbaAsno: {}. Applying alternative logic.", ccbaAsno);

                // Kakao API 호출을 위한 URL 구성
                String query = URLEncoder.encode(extractBeforeComma(detail.getCcbaLcad()), StandardCharsets.UTF_8); // 예시
                                                                                                                    // 주소
                String url = "https://dapi.kakao.com/v2/local/search/address.json?query="
                        + extractBeforeComma(detail.getCcbaLcad());
                logger.debug("Longitude is 0 for query: {}. Applying alternative logic.", query);

                // HTTP Headers 설정
                HttpHeaders headers = new HttpHeaders();
                headers.add(HttpHeaders.AUTHORIZATION, "KakaoAK " + kakaoApiKey); // 'Authorization' 키는 대문자로 설정

                // 요청 엔티티 생성
                HttpEntity<String> entity = new HttpEntity<>(headers);

                try {
                    // GET 요청 보내기
                    ResponseEntity<String> response = restTemplate.exchange(
                            url,
                            HttpMethod.GET,
                            entity,
                            String.class);

                    // 응답 확인
                    if (response.getStatusCode() == HttpStatus.OK) {
                        logger.debug("Kakao API response: {}", response.getBody());

                        // 응답 본문을 JsonNode로 변환 (Jackson 사용)
                        ObjectMapper mapper = new ObjectMapper();
                        JsonNode root = mapper.readTree(response.getBody());

                        // documents 배열에서 첫 번째 요소의 x, y 값 가져오기
                        JsonNode documents = root.path("documents");
                        if (documents.isArray() && documents.size() > 0) {
                            JsonNode firstDoc = documents.get(0); // 첫 번째 문서 선택
                            String longitude = firstDoc.path("x").asText(); // 경도 (x)
                            String latitude = firstDoc.path("y").asText(); // 위도 (y)

                            // 파싱한 경도와 위도를 detail 객체에 설정
                            detail.setLongitude(Double.parseDouble(longitude));
                            detail.setLatitude(Double.parseDouble(latitude));

                            logger.debug("Updated HeritageDetailDto with longitude: {}, latitude: {}", longitude,
                                    latitude);
                        }

                    } else {
                        logger.error("Kakao API 호출 실패: {}", response.getStatusCode());
                    }

                } catch (Exception e) {
                    logger.error("Error during Kakao API request", e);
                    throw new RuntimeException("Kakao API 호출 중 오류 발생", e);
                }
            }

            // 영상 데이터 가져오기 (단일 비디오 URL)
            String videoUrl = "https://www.khs.go.kr/cha/SearchVideoOpenapi.do?ccbaKdcd="
                    + ccbaKdcd + "&ccbaAsno=" + ccbaAsno + "&ccbaCtcd=" + ccbaCtcd + "&ccbaGbn=kr";
            String videoData = getXmlFromUrl(videoUrl);
            logger.debug("Received Video Data: {}", videoData);

            // 비디오 URL 파싱 후 단일 URL로 설정
            String parsedVideoUrl = parseSingleHeritageVideoXml(videoData);
            detail.setVideoUrl(parsedVideoUrl);

            // 이미지 데이터 가져오기
            String imageUrl = "https://www.khs.go.kr/cha/SearchImageOpenapi.do?ccbaKdcd="
                    + ccbaKdcd + "&ccbaAsno=" + ccbaAsno + "&ccbaCtcd=" + ccbaCtcd;
            String imageData = getXmlFromUrl(imageUrl);
            List<ImageDto> imageList = parseHeritageImageXml(imageData); // 이미지 데이터 파싱
            detail.setImages(imageList);

            return detail;
        } catch (Exception e) {
            logger.error("Error fetching or parsing heritage detail", e);
            return null;
        }
    }

    public Map<String, List<RelatedAttractionDto>> fetchHeritageDetailRelatedAttractions(double mapX, double mapY)
            throws URISyntaxException, UnsupportedEncodingException, JsonProcessingException {
        return getOrLoad(relatedAttractionCache, cacheKey("related-coordinate", mapX, mapY), RELATED_CACHE_TTL_MILLIS,
                () -> {
                    try {
                        return loadHeritageDetailRelatedAttractions(mapX, mapY);
                    } catch (Exception e) {
                        logger.error("Error loading related attractions for coordinate: {}, {}", mapX, mapY, e);
                        return createEmptyRelatedAttractionMap();
                    }
                }, this::hasRelatedAttractionItems);
    }

    private Map<String, List<RelatedAttractionDto>> loadHeritageDetailRelatedAttractions(double mapX, double mapY)
            throws URISyntaxException, UnsupportedEncodingException, JsonProcessingException {

        // UTF-8로 인코딩된 API 키
        String encodedKey = URLEncoder.encode(data_key, "UTF-8");

        // API 요청 URL 생성
        String[] contentTypes = { "12", "32", "39" }; // 관광지, 숙박, 음식점 contentTypeId
        String[] typeNames = { "relatedAttractions", "accommodations", "restaurants" }; // 반환할 JSON 키 이름
        String[] urls = new String[contentTypes.length];
        Map<String, List<RelatedAttractionDto>> resultMap = createEmptyRelatedAttractionMap();
        LDongCode lDongCode = fetchLDongCodeByCoordinate(mapX, mapY);
        String lDongParams = buildLDongParams(lDongCode);

        for (int i = 0; i < contentTypes.length; i++) {
            urls[i] = String.format(
                    "https://apis.data.go.kr/B551011/KorService2/locationBasedList2?serviceKey=%s&numOfRows=%s&pageNo=1&MobileOS=ETC&MobileApp=HeritageLoad&_type=json&arrange=C&mapX=%s&mapY=%s&radius=1000&contentTypeId=%s%s%s",
                    encodedKey, relatedFetchRows(RELATED_RECOMMENDATION_MAX_COUNT), mapX, mapY, contentTypes[i], lDongParams,
                    buildTourApiV2ClassificationParams(contentTypes[i]));
        }

        fetchRelatedItemsInParallel(resultMap, typeNames, urls, RELATED_RECOMMENDATION_MAX_COUNT);

        return resultMap; // 관련 관광지, 숙박, 음식점 DTO 리스트를 포함하는 맵 반환
    }

    public Map<String, List<RelatedAttractionDto>> fetchHeritageDetailRelatedAttractionsArea(Integer maxCount,
            String areaCode, String sigunguCode)
            throws URISyntaxException, UnsupportedEncodingException, JsonProcessingException {
        return getOrLoad(relatedAttractionCache, cacheKey("related-area", maxCount, areaCode, sigunguCode),
                RELATED_CACHE_TTL_MILLIS, () -> {
                    try {
                        return loadHeritageDetailRelatedAttractionsArea(maxCount, areaCode, sigunguCode);
                    } catch (Exception e) {
                        logger.error("Error loading related attractions for area: {}, {}", areaCode, sigunguCode, e);
                        return createEmptyRelatedAttractionMap();
                    }
                }, this::hasRelatedAttractionItems);
    }

    private Map<String, List<RelatedAttractionDto>> loadHeritageDetailRelatedAttractionsArea(Integer maxCount,
            String areaCode, String sigunguCode)
            throws URISyntaxException, UnsupportedEncodingException, JsonProcessingException {
        // UTF-8로 인코딩된 API 키
        String encodedKey = URLEncoder.encode(data_key, "UTF-8");
        String areaName = getSimpleAreaName(areaCode);
        String sigunguName = normalizeSigunguName(sigunguCode);
        String[] contentTypes = { "12", "32", "39" }; // 관광지, 숙박, 음식점 contentTypeId
        String[] typeNames = { "relatedAttractions", "accommodations", "restaurants" }; // 반환할 JSON 키 이름
        Map<String, List<RelatedAttractionDto>> resultMap = createEmptyRelatedAttractionMap();

        // TourAPI v2(KorService2) 데이터는 대부분 구 지역코드(areaCode/sigunguCode)가 비어 있고 법정동 코드만 채워져 있다.
        // 두 코드를 함께 걸면 교집합이 거의 남지 않으므로(예: 용산구 관광지 37건 → 1건) 법정동 코드로만 조회한다.
        String regionParams;
        LDongCode lDongCode = resolveLDongCodeByArea(encodedKey, areaName, sigunguName);
        if (lDongCode != null) {
            regionParams = buildLDongParams(lDongCode);
        } else {
            String legacyAreaCode = getOfficialAreaCode(areaName);
            if (legacyAreaCode == null || !legacyAreaCode.matches("\\d+")) {
                logger.warn("Unable to resolve region for related attractions. area={}, sigungu={}", areaCode, sigunguCode);
                return resultMap;
            }
            logger.warn("Legal dong code not found; falling back to legacy areaCode. area={}, sigungu={}",
                    areaCode, sigunguCode);
            regionParams = "&areaCode=" + legacyAreaCode;
        }

        // API 요청 URL 생성
        String[] urls = new String[contentTypes.length];
        for (int i = 0; i < contentTypes.length; i++) {
            urls[i] = String.format(
                    "https://apis.data.go.kr/B551011/KorService2/areaBasedList2?serviceKey=%s&numOfRows=%s&pageNo=1&MobileOS=ETC&MobileApp=HeritageLoad&_type=json&arrange=C&contentTypeId=%s%s%s",
                    encodedKey, relatedFetchRows(maxCount), contentTypes[i], regionParams,
                    buildTourApiV2ClassificationParams(contentTypes[i]));
        }

        fetchRelatedItemsInParallel(resultMap, typeNames, urls, maxCount);

        return resultMap; // 관련 관광지, 숙박, 음식점 DTO 리스트를 포함하는 맵 반환
    }

    private static String normalizeSigunguName(String sigunguName) {
        if (sigunguName == null) {
            return null;
        }
        String trimmed = sigunguName.trim();
        // 앱이 구/군이 없을 때 문자열 "null"을 보낸다.
        return trimmed.isEmpty() || "null".equals(trimmed) ? null : trimmed;
    }

    private void fetchRelatedItemsInParallel(Map<String, List<RelatedAttractionDto>> resultMap, String[] typeNames,
            String[] urls, Integer maxCount) {
        ExecutorService executor = Executors.newFixedThreadPool(typeNames.length);
        try {
            List<CompletableFuture<Map.Entry<String, List<RelatedAttractionDto>>>> futures = new ArrayList<>();
            for (int i = 0; i < typeNames.length; i++) {
                final int index = i;
                futures.add(CompletableFuture.supplyAsync(
                        () -> fetchRelatedItems(typeNames[index], urls[index], maxCount), executor));
            }

            CompletableFuture.allOf(futures.toArray(new CompletableFuture[0])).join();
            for (CompletableFuture<Map.Entry<String, List<RelatedAttractionDto>>> future : futures) {
                Map.Entry<String, List<RelatedAttractionDto>> entry = future.join();
                resultMap.put(entry.getKey(), entry.getValue());
            }
        } finally {
            executor.shutdown();
        }
    }

    private Map.Entry<String, List<RelatedAttractionDto>> fetchRelatedItems(String typeName, String url,
            Integer maxCount) {
        try {
            ResponseEntity<String> responseEntity = restTemplate.getForEntity(new URI(url), String.class);
            String jsonString = responseEntity.getBody();
            if (!hasText(jsonString)) {
                logger.warn("Empty response from TourAPI for {}", typeName);
                return new AbstractMap.SimpleEntry<>(typeName, new ArrayList<>());
            }

            ObjectMapper mapper = new ObjectMapper();
            JsonNode root = mapper.readTree(jsonString);
            if (!isTourApiSuccess(root, typeName)) {
                return new AbstractMap.SimpleEntry<>(typeName, new ArrayList<>());
            }
            JsonNode itemsNode = root.path("response").path("body").path("items").path("item");
            return new AbstractMap.SimpleEntry<>(typeName, buildRelatedItems(itemsNode, maxCount));
        } catch (RestClientException | JsonProcessingException | URISyntaxException e) {
            logger.error("Error fetching {} from external tourism API: {}", typeName, redactServiceKey(e.toString()));
            return new AbstractMap.SimpleEntry<>(typeName, new ArrayList<>());
        }
    }

    /**
     * TourAPI는 키 오류 등 실패 시에도 HTTP 200으로 오류 본문을 돌려준다.
     * 이를 확인하지 않으면 빈 목록으로 조용히 처리되어 원인을 알 수 없으므로, 실패 사유를 로그로 남긴다.
     */
    static boolean isTourApiSuccess(JsonNode root, String operation) {
        String resultCode = root.path("response").path("header").path("resultCode").asText("");
        if ("0000".equals(resultCode)) {
            return true;
        }

        String reason;
        JsonNode errorHeader = root.path("OpenAPI_ServiceResponse").path("cmmMsgHeader");
        if (!resultCode.isEmpty()) {
            reason = resultCode + " " + root.path("response").path("header").path("resultMsg").asText("");
        } else if (!errorHeader.isMissingNode()) {
            reason = errorHeader.path("returnReasonCode").asText("") + " " + errorHeader.path("errMsg").asText("");
        } else if (root.has("resultCode")) {
            reason = root.path("resultCode").asText("") + " " + root.path("resultMsg").asText("");
        } else {
            reason = "unexpected response format";
        }
        logger.warn("TourAPI request failed. operation={}, reason={}", operation, reason.trim());
        return false;
    }

    static String redactServiceKey(String message) {
        return message == null ? null : message.replaceAll("serviceKey=[^&\\s\"]*", "serviceKey=***");
    }

    private Map<String, List<RelatedAttractionDto>> createEmptyRelatedAttractionMap() {
        Map<String, List<RelatedAttractionDto>> resultMap = new HashMap<>();
        resultMap.put("relatedAttractions", new ArrayList<>());
        resultMap.put("accommodations", new ArrayList<>());
        resultMap.put("restaurants", new ArrayList<>());
        return resultMap;
    }

    private int relatedFetchRows(Integer maxCount) {
        int safeMaxCount = maxCount == null || maxCount <= 0 ? RELATED_RECOMMENDATION_MAX_COUNT : maxCount;
        return Math.min(50, Math.max(30, safeMaxCount * 4));
    }

    private List<RelatedAttractionDto> buildRelatedItems(JsonNode itemsNode, Integer maxCount) {
        int safeMaxCount = maxCount == null || maxCount <= 0 ? RELATED_RECOMMENDATION_MAX_COUNT : maxCount;
        List<RelatedAttractionDto> withImages = new ArrayList<>();
        List<RelatedAttractionDto> withoutImages = new ArrayList<>();

        if (itemsNode == null || itemsNode.isMissingNode() || itemsNode.isNull()) {
            return withImages;
        }

        List<JsonNode> rawItems = new ArrayList<>();
        if (itemsNode.isArray()) {
            itemsNode.forEach(rawItems::add);
        } else if (itemsNode.isObject()) {
            rawItems.add(itemsNode);
        }

        for (JsonNode item : rawItems) {
            RelatedAttractionDto attraction = toRelatedAttraction(item);
            if (attraction == null) {
                continue;
            }

            if (hasText(attraction.getFirstImage())) {
                withImages.add(attraction);
            } else {
                withoutImages.add(attraction);
            }
        }

        List<RelatedAttractionDto> result = new ArrayList<>();
        appendUpTo(result, withImages, safeMaxCount);
        appendUpTo(result, withoutImages, safeMaxCount);
        return result;
    }

    private RelatedAttractionDto toRelatedAttraction(JsonNode item) {
        String contentId = item.path("contentid").asText(null);
        String title = item.path("title").asText(null);
        String addr1 = item.path("addr1").asText(null);
        String addr2 = item.path("addr2").asText(null);
        String firstImage = toClientImageUrl(
                normalizeTourImageUrl(firstNonBlank(item.path("firstimage").asText(""),
                        item.path("firstimage2").asText(""))),
                THUMBNAIL_IMAGE_WIDTH);
        String mapXStr = item.path("mapx").asText(null);
        String mapYStr = item.path("mapy").asText(null);
        String contentTypeId = item.path("contenttypeid").asText(null);

        if (!hasText(contentId) || !hasText(title)) {
            return null;
        }

        String areaName = getSimpleAreaName(extractAreaNameFromAddr(addr1));
        String districtName = extractDistrictFromAddr(addr1);
        String addr3 = (areaName != null ? areaName : "") + " " + (districtName != null ? districtName : "");

        return new RelatedAttractionDto(contentId, title, addr1, addr2, addr3, firstImage, mapXStr, mapYStr,
                contentTypeId);
    }

    private void appendUpTo(List<RelatedAttractionDto> target, List<RelatedAttractionDto> source, int maxCount) {
        for (RelatedAttractionDto item : source) {
            if (target.size() >= maxCount) {
                return;
            }
            target.add(item);
        }
    }

    private String firstNonBlank(String... values) {
        for (String value : values) {
            if (hasText(value)) {
                return value;
            }
        }
        return "";
    }

    private String buildTourApiV2ClassificationParams(String contentTypeId) {
        if ("39".equals(contentTypeId)) {
            return "&lclsSystm1=FD&lclsSystm2=FD01&lclsSystm3=FD010100";
        }

        return "";
    }

    private String buildLDongParams(LDongCode lDongCode) {
        if (lDongCode == null || lDongCode.regnCd == null) {
            return "";
        }
        if (lDongCode.signguCd == null) {
            return "&lDongRegnCd=" + lDongCode.regnCd;
        }

        return "&lDongRegnCd=" + lDongCode.regnCd + "&lDongSignguCd=" + lDongCode.signguCd;
    }

    private LDongCode fetchLDongCodeByCoordinate(double mapX, double mapY) {
        String url = "https://dapi.kakao.com/v2/local/geo/coord2regioncode.json?x=" + mapX + "&y=" + mapY;
        HttpHeaders headers = new HttpHeaders();
        headers.add(HttpHeaders.AUTHORIZATION, "KakaoAK " + kakaoApiKey);
        HttpEntity<String> entity = new HttpEntity<>(headers);

        try {
            ResponseEntity<String> response = restTemplate.exchange(url, HttpMethod.GET, entity, String.class);
            ObjectMapper mapper = new ObjectMapper();
            JsonNode documents = mapper.readTree(response.getBody()).path("documents");

            if (documents.isArray()) {
                for (JsonNode document : documents) {
                    if ("B".equals(document.path("region_type").asText())) {
                        return toLDongCode(document.path("code").asText(null));
                    }
                }
            }
        } catch (RestClientException | JsonProcessingException e) {
            logger.error("Error fetching legal dong code from Kakao coordinate API", e);
        }

        return null;
    }

    /**
     * 시도명(예: "서울")과 시군구명(예: "용산구")으로 법정동 코드를 찾는다.
     * 시도를 못 찾으면 null, 시군구를 못 찾으면 시도 코드만 담아 반환한다(시도 단위 조회).
     */
    private LDongCode resolveLDongCodeByArea(String encodedKey, String areaName, String sigunguName) {
        if (!hasText(areaName)) {
            return null;
        }

        String regnCd = findLDongRegionCode(fetchLDongCodes(encodedKey, null), areaName);
        if (regnCd == null) {
            return null;
        }
        if (!hasText(sigunguName)) {
            return new LDongCode(regnCd, null);
        }

        String signguCd = findLDongSignguCode(fetchLDongCodes(encodedKey, regnCd), sigunguName);
        if (signguCd == null) {
            logger.warn("Legal dong sigungu code not found; using region only. area={}, sigungu={}", areaName, sigunguName);
        }
        return new LDongCode(regnCd, signguCd);
    }

    /** 법정동 코드 목록(이름 → 코드). regnCd가 null이면 시도 목록, 아니면 해당 시도의 시군구 목록. */
    private Map<String, String> fetchLDongCodes(String encodedKey, String regnCd) {
        return getOrLoad(lDongCodeCache, cacheKey("ldong", regnCd == null ? "root" : regnCd), LDONG_CODE_CACHE_TTL_MILLIS,
                () -> loadLDongCodes(encodedKey, regnCd), codes -> codes != null && !codes.isEmpty());
    }

    private Map<String, String> loadLDongCodes(String encodedKey, String regnCd) {
        Map<String, String> codes = new LinkedHashMap<>();
        String url = String.format(
                "https://apis.data.go.kr/B551011/KorService2/ldongCode2?serviceKey=%s&numOfRows=100&pageNo=1&MobileOS=ETC&MobileApp=HeritageLoad&_type=json%s",
                encodedKey, regnCd == null ? "" : "&lDongRegnCd=" + regnCd);

        try {
            ResponseEntity<String> response = restTemplate.getForEntity(new URI(url), String.class);
            JsonNode root = new ObjectMapper().readTree(response.getBody());
            if (!isTourApiSuccess(root, "ldongCode2")) {
                return codes;
            }

            JsonNode items = root.path("response").path("body").path("items").path("item");
            List<JsonNode> itemList = new ArrayList<>();
            if (items.isArray()) {
                items.forEach(itemList::add);
            } else if (items.isObject()) {
                itemList.add(items);
            }
            for (JsonNode item : itemList) {
                String name = item.path("name").asText("");
                String code = item.path("code").asText("");
                if (!name.isEmpty() && !code.isEmpty()) {
                    codes.putIfAbsent(name, code);
                }
            }
        } catch (RestClientException | JsonProcessingException | URISyntaxException e) {
            logger.error("Error fetching legal dong codes. regnCd={}: {}", regnCd, redactServiceKey(e.toString()));
        }

        return codes;
    }

    /**
     * 시도 코드 찾기. 공식 명칭을 약칭으로 바꿔 비교하고("서울특별시" → "서울"),
     * 통합 행정구역처럼 이름에 약칭이 포함된 경우도 허용한다("전남광주통합특별시" ← "광주", "전남").
     */
    static String findLDongRegionCode(Map<String, String> regions, String areaName) {
        if (regions == null || areaName == null) {
            return null;
        }
        String simpleArea = getSimpleAreaName(areaName);
        for (Map.Entry<String, String> region : regions.entrySet()) {
            if (simpleArea.equals(getSimpleAreaName(region.getKey()))) {
                return region.getValue();
            }
        }
        for (Map.Entry<String, String> region : regions.entrySet()) {
            if (region.getKey().contains(simpleArea)) {
                return region.getValue();
            }
        }
        return null;
    }

    /**
     * 시군구 코드 찾기. 구가 있는 시(예: "수원시")는 시 코드(수원시=110)로 조회하면 결과가 0건이고
     * 데이터가 구 코드(수원시 장안구=111 …)에 붙어 있으므로, 하위 구가 있으면 첫 번째 구 코드를 쓴다.
     */
    static String findLDongSignguCode(Map<String, String> signgus, String sigunguName) {
        if (signgus == null || sigunguName == null) {
            return null;
        }
        String childPrefix = sigunguName + " ";
        for (Map.Entry<String, String> signgu : signgus.entrySet()) {
            if (signgu.getKey().startsWith(childPrefix)) {
                return signgu.getValue();
            }
        }
        return signgus.get(sigunguName);
    }

    private LDongCode toLDongCode(String legalDongCode) {
        if (legalDongCode == null || legalDongCode.length() < 5) {
            return null;
        }

        return new LDongCode(legalDongCode.substring(0, 2), legalDongCode.substring(2, 5));
    }

    private static class LDongCode {
        private final String regnCd;
        private final String signguCd;

        private LDongCode(String regnCd, String signguCd) {
            this.regnCd = regnCd;
            this.signguCd = signguCd;
        }
    }

    public HeritageDetailDto fetchHeritageSimpleDetailByAsno(String ccbaAsno, String ccbaKdcd, String ccbaCtcd) {
        return getOrLoad(simpleDetailCache, cacheKey("simple-detail", ccbaAsno, ccbaKdcd, ccbaCtcd),
                DETAIL_CACHE_TTL_MILLIS, () -> loadHeritageSimpleDetailByAsno(ccbaAsno, ccbaKdcd, ccbaCtcd),
                Objects::nonNull);
    }

    /** 목록 카드에 쓸 대표 이미지(프록시 썸네일) 주소. 이미지가 없으면 null. 상세 요약 캐시(24시간)를 같이 쓴다. */
    public String fetchThumbnailUrl(String ccbaAsno, String ccbaKdcd, String ccbaCtcd) {
        HeritageDetailDto detail = fetchHeritageSimpleDetailByAsno(ccbaAsno, ccbaKdcd, ccbaCtcd);
        if (detail == null || !hasText(detail.getImageUrl())) {
            return null;
        }
        return toThumbnailImageUrl(detail.getImageUrl());
    }

    private HeritageDetailDto loadHeritageSimpleDetailByAsno(String ccbaAsno, String ccbaKdcd, String ccbaCtcd) {
        logger.debug("fetchHeritageDetailByAsno: ccbaAsno={}", ccbaAsno);

        String detailUrl = "https://www.khs.go.kr/cha/SearchKindOpenapiDt.do?ccbaKdcd="
                + ccbaKdcd + "&ccbaAsno=" + ccbaAsno + "&ccbaCtcd=" + ccbaCtcd;

        for (int attempt = 1; attempt <= 3; attempt++) {
            try {
                String xmlData = getXmlFromUrl(detailUrl);
                HeritageDetailDto detail = parseHeritageDetailXml(xmlData);

                if (hasUsefulDetail(detail)) {
                    if (!hasText(detail.getImageUrl())) {
                        String fallbackImageUrl = fetchFirstHeritageImageUrl(ccbaAsno, ccbaKdcd, ccbaCtcd);
                        if (hasText(fallbackImageUrl)) {
                            detail.setImageUrl(fallbackImageUrl);
                        }
                    }
                    return detail;
                }
            } catch (Exception e) {
                logger.error("Error fetching or parsing heritage detail. ccbaAsno={}, attempt={}", ccbaAsno, attempt, e);
            }
            sleepBeforeRetry(attempt);
        }

        String fallbackImageUrl = fetchFirstHeritageImageUrl(ccbaAsno, ccbaKdcd, ccbaCtcd);
        if (hasText(fallbackImageUrl)) {
            HeritageDetailDto detail = new HeritageDetailDto();
            detail.setImageUrl(fallbackImageUrl);
            return detail;
        }
        return null;
    }

    private void applySimpleDetailToItem(HeritageItemDto item, HeritageDetailDto detail, boolean includeTextFields) {
        if (item == null || detail == null) {
            return;
        }

        if (hasText(detail.getImageUrl())) {
            item.setImageUrl(toThumbnailImageUrl(detail.getImageUrl()));
        }
        if (!includeTextFields) {
            return;
        }
        if (hasText(detail.getCcmaName())) {
            item.setCcmaName(detail.getCcmaName());
        }
        if (hasText(detail.getCcbaMnm1())) {
            item.setCcbaMnm1(detail.getCcbaMnm1());
        }
        if (hasText(detail.getCcbaCtcdNm())) {
            item.setCcbaCtcdNm(detail.getCcbaCtcdNm());
        }
        if (hasText(detail.getCcsiName())) {
            item.setCcsiName(detail.getCcsiName());
        }
    }

    public HeritageResponseDto fetchHomeAllHeritageItems(String pageIndex, String pageUnit, String ccbaKdcd) {
        return getOrLoad(heritageResponseCache, cacheKey("home-all", pageIndex, pageUnit, ccbaKdcd),
                LIST_CACHE_TTL_MILLIS, () -> loadHomeAllHeritageItems(pageIndex, pageUnit, ccbaKdcd),
                this::hasResponseItems);
    }

    private HeritageResponseDto loadHomeAllHeritageItems(String pageIndex, String pageUnit, String ccbaKdcd) {

        String url = "https://www.khs.go.kr/cha/SearchKindOpenapiList.do?pageUnit=" + pageUnit + "&pageIndex="
                + pageIndex + "&ccbaCncl=N&ccbaKdcd=" + ccbaKdcd;
        String xmlData = getXmlFromUrl(url);

        // totalCnt 파싱
        int totalCnt = parseTotalCntFromXml(xmlData);

        List<HeritageItemDto> heritageItems = parseHeritageXml(xmlData);

        // 병렬 처리용 Executor 생성
        Executor executor = Executors.newFixedThreadPool(DETAIL_FETCH_THREADS);

        // 각 항목에 대해 비동기로 상세 정보 가져오기 및 이미지 URL 설정
        List<CompletableFuture<Void>> futures = heritageItems.stream()
                .map(item -> CompletableFuture.runAsync(() -> {
                    HeritageDetailDto detail = fetchHeritageSimpleDetailByAsno(item.getCcbaAsno(), item.getCcbaKdcd(),
                            item.getCcbaCtcd());
                    applySimpleDetailToItem(item, detail, false);
                }, executor))
                .collect(Collectors.toList());

        // 모든 비동기 작업이 완료될 때까지 대기
        CompletableFuture.allOf(futures.toArray(new CompletableFuture[0])).join();
        ((ExecutorService) executor).shutdown();

        return new HeritageResponseDto(totalCnt, heritageItems);
    }

    // XML 데이터 파싱(리스트)
    public List<HeritageItemDto> parseHeritageXml(String xmlData) {
        List<HeritageItemDto> heritageList = new ArrayList<>();

        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            DocumentBuilder builder = factory.newDocumentBuilder();
            Document document = builder.parse(new InputSource(new StringReader(xmlData)));

            NodeList itemList = document.getElementsByTagName("item");
            for (int i = 0; i < itemList.getLength(); i++) {
                Element itemElement = (Element) itemList.item(i);

                HeritageItemDto dto = new HeritageItemDto();
                // dto.setSn(Integer.parseInt(getTagValue("sn", itemElement)));
                dto.setCcmaName(getTagValue("ccmaName", itemElement));
                dto.setCcbaMnm1(getTagValue("ccbaMnm1", itemElement));
                dto.setCcbaCtcdNm(getTagValue("ccbaCtcdNm", itemElement));
                dto.setCcsiName(getTagValue("ccsiName", itemElement));
                // dto.setCcbaAdmin(getTagValue("ccbaAdmin", itemElement));
                dto.setCcbaKdcd(getTagValue("ccbaKdcd", itemElement));
                dto.setCcbaCtcd(getTagValue("ccbaCtcd", itemElement));
                dto.setCcbaAsno(getTagValue("ccbaAsno", itemElement));
                // dto.setCcbaCncl(getTagValue("ccbaCncl", itemElement));
                // dto.setLongitude(Double.parseDouble(getTagValue("longitude", itemElement)));
                // dto.setLatitude(Double.parseDouble(getTagValue("latitude", itemElement)));
                // dto.setRegDt(getTagValue("regDt", itemElement));

                heritageList.add(dto);
            }
        } catch (Exception e) {
            logger.error("XML 파싱 에러 발생! 수신된 데이터: {}", xmlData);
            e.printStackTrace();
        }

        return heritageList;
    }

    private int parseTotalCntFromXml(String xmlData) {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            DocumentBuilder builder = factory.newDocumentBuilder();
            Document document = builder.parse(new InputSource(new StringReader(xmlData)));

            Element totalCntElement = (Element) document.getElementsByTagName("totalCnt").item(0);
            if (totalCntElement != null) {
                return Integer.parseInt(totalCntElement.getTextContent());
            }
        } catch (Exception e) {
            logger.error("Error parsing totalCnt from XML", e);
        }
        return 0; // 에러 발생 시 기본 값 0 반환
    }

    // XML 데이터 파싱 (상세 정보)
    private HeritageDetailDto parseHeritageDetailXml(String xmlData) {
        HeritageDetailDto detail = new HeritageDetailDto();

        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            DocumentBuilder builder = factory.newDocumentBuilder();
            Document document = builder.parse(new InputSource(new StringReader(xmlData)));

            Element itemElement = (Element) document.getElementsByTagName("item").item(0);

            if (itemElement != null) {
                detail.setCcbaLcad(getTagValue("ccbaLcad", itemElement));
                // 기본 정보
                detail.setCcbaKdcd(getTagValue("ccbaKdcd", document.getDocumentElement()));
                detail.setCcbaAsno(getTagValue("ccbaAsno", document.getDocumentElement()));
                detail.setCcbaCtcd(getTagValue("ccbaCtcd", document.getDocumentElement()));
                detail.setCcbaCpno(getTagValue("ccbaCpno", document.getDocumentElement()));
                detail.setLongitude(parseDoubleOrDefault(getTagValue("longitude", document.getDocumentElement()), 0.0));
                detail.setLatitude(parseDoubleOrDefault(getTagValue("latitude", document.getDocumentElement()), 0.0));

                // item 태그 내 정보
                detail.setCcmaName(getTagValue("ccmaName", itemElement));
                detail.setCrltsnoNm(getTagValue("crltsnoNm", itemElement)); // crltsnoNm 값 가져오기
                detail.setCcbaMnm1(getTagValue("ccbaMnm1", itemElement));
                detail.setCcbaMnm2(getTagValue("ccbaMnm2", itemElement));
                detail.setGcodeName(getTagValue("gcodeName", itemElement));
                detail.setBcodeName(getTagValue("bcodeName", itemElement));
                detail.setMcodeName(getTagValue("mcodeName", itemElement));
                detail.setScodeName(getTagValue("scodeName", itemElement));
                detail.setCcbaQuan(getTagValue("ccbaQuan", itemElement));
                detail.setCcbaAsdt(getTagValue("ccbaAsdt", itemElement));
                detail.setCcbaCtcdNm(getTagValue("ccbaCtcdNm", itemElement));
                detail.setCcsiName(getTagValue("ccsiName", itemElement));
                detail.setCcbaLcad(getTagValue("ccbaLcad", itemElement));
                detail.setCcceName(getTagValue("ccceName", itemElement));
                detail.setCcbaPoss(getTagValue("ccbaPoss", itemElement));
                detail.setCcbaAdmin(getTagValue("ccbaAdmin", itemElement));
                detail.setCcbaCncl(getTagValue("ccbaCncl", itemElement));
                detail.setCcbaCndt(getTagValue("ccbaCndt", itemElement));
                detail.setImageUrl(toClientImageUrl(normalizeImageUrl(getTagValue("imageUrl", itemElement)),
                        DETAIL_IMAGE_WIDTH));
                detail.setContent(getTagValue("content", itemElement));
            } else {
                logger.error("Item element not found in the XML response.");
            }
        } catch (Exception e) {
            logger.error("Heritage 상세 XML 파싱 에러 발생! 수신된 데이터: {}", xmlData);
            logger.error("Error parsing heritage detail XML", e);
        }

        return detail;
    }

    // XML 데이터 파싱 (영상)
    private List<String> parseHeritageVideoXml(String xmlData) {
        List<String> videoUrls = new ArrayList<>();
        // logger.info("Received video XML Data: {}", xmlData);

        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            DocumentBuilder builder = factory.newDocumentBuilder();
            Document document = builder.parse(new InputSource(new StringReader(xmlData)));

            NodeList itemList = document.getElementsByTagName("item");
            for (int i = 0; i < itemList.getLength(); i++) {
                Element itemElement = (Element) itemList.item(i);
                // 각 <item> 안의 <videoUrl> 태그 값을 가져옴
                String videoUrl = getTagValue("videoUrl", itemElement);

                // 비어 있거나 기본 경로로 끝나는 URL인 경우 빈 값으로 처리
                if (videoUrl != null && !videoUrl.isEmpty() && !videoUrl.endsWith("/")) {
                    videoUrls.add(videoUrl);
                } else {
                    videoUrls.add(""); // 빈 값을 리스트에 추가
                    logger.warn("Video URL is empty or default path: {}", videoUrl);
                }
            }
        } catch (Exception e) {
            logger.error("Error parsing video XML", e);
        }
        return videoUrls;
    }

    // 비디오 XML 데이터에서 단일 비디오 URL을 파싱하는 메서드
    private String parseSingleHeritageVideoXml(String videoData) {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            DocumentBuilder builder = factory.newDocumentBuilder();
            Document document = builder.parse(new InputSource(new StringReader(videoData)));

            // <item> 태그에서 첫 번째 비디오 URL 추출
            NodeList itemList = document.getElementsByTagName("item");
            if (itemList.getLength() > 0) {
                Element itemElement = (Element) itemList.item(0);

                // 각 <item> 안의 <videoUrl> 태그 값을 가져옴
                String videoUrl = getTagValue("videoUrl", itemElement);

                // 비어 있거나 기본 경로로 끝나는 URL인 경우 빈 값으로 처리
                if (videoUrl != null && !videoUrl.isEmpty() && !videoUrl.endsWith("/")) {
                    return videoUrl;
                } else {
                    logger.warn("Video URL is empty or default path: {}", videoUrl);
                    return ""; // 빈 값을 반환
                }
            }
        } catch (Exception e) {
            logger.error("Error parsing single video XML", e);
        }
        return ""; // 예외 발생 시 빈 값 반환
    }

    // XML 데이터 파싱 (이미지)
    private List<ImageDto> parseHeritageImageXml(String xmlData) {
        List<ImageDto> imageList = new ArrayList<>();
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            DocumentBuilder builder = factory.newDocumentBuilder();
            Document document = builder.parse(new InputSource(new StringReader(xmlData)));

            // item 태그 내에서 모든 자식 요소를 가져옴
            NodeList itemList = document.getElementsByTagName("item");

            for (int i = 0; i < itemList.getLength(); i++) {
                Element itemElement = (Element) itemList.item(i);

                // item 내에서 모든 sn 태그를 찾아서 처리
                NodeList snList = itemElement.getElementsByTagName("sn");

                for (int j = 0; j < snList.getLength(); j++) {
                    // 해당 sn에 연결된 imageUrl과 ccimDesc를 가져옴
                    String imageUrl = getTagValue("imageUrl", itemElement, j);
                    String description = getTagValue("ccimDesc", itemElement, j);

                    // 이미지 URL이 유효한 경우 리스트에 추가
                    if (imageUrl != null && !imageUrl.isEmpty()) {
                        ImageDto imageDto = new ImageDto();
                        imageDto.setImageUrl(toClientImageUrl(normalizeImageUrl(imageUrl),
                                DETAIL_GALLERY_IMAGE_WIDTH));
                        imageDto.setDescription(description);

                        imageList.add(imageDto);
                    }
                }
            }
        } catch (Exception e) {
            logger.error("Error parsing image XML", e);
        }
        return imageList;
    }

    // 특정 태그값을 인덱스별로 가져오는 함수
    private String getTagValue(String tag, Element element, int index) {
        NodeList nodeList = element.getElementsByTagName(tag);
        if (nodeList != null && nodeList.getLength() > index) {
            return nodeList.item(index).getTextContent();
        }
        return "";
    }

    // 빈 문자열이나 null일 경우 기본 값을 사용해 double로 파싱하는 메서드
    private double parseDoubleOrDefault(String value, double defaultValue) {
        if (value == null || value.isEmpty()) {
            return defaultValue;
        }
        try {
            return Double.parseDouble(value);
        } catch (NumberFormatException e) {
            logger.warn("Failed to parse double value: " + value, e);
            return defaultValue;
        }
    }

    // XML 태그 값 추출
    private String getTagValue(String tag, Element element) {
        try {
            NodeList nodeList = element.getElementsByTagName(tag);
            if (nodeList != null && nodeList.getLength() > 0) {
                Node node = nodeList.item(0);
                if (node != null) {
                    // getTextContent()를 사용하여 모든 텍스트와 CDATA 섹션을 가져옴
                    String value = node.getTextContent().replaceAll("\\s+", " ").trim();
                    // logger.info("Tag: {}, Value: {}", tag, value); // 로깅 추가
                    return value;
                }
            }
        } catch (Exception e) {
            logger.error("Error getting tag value for tag: " + tag, e);
        }
        return ""; // 빈 문자열 반환
    }

    private String extractAreaNameFromAddr(String addr) {
        if (addr == null || addr.isEmpty())
            return null;
        // 예시: "서울특별시 중구 을지로 66" -> "서울특별시"
        String[] parts = addr.split(" ");

        return parts.length > 0 ? parts[0] : null; // 첫 번째 요소를 지역명으로 반환
    }

    // 구/군 정보 추출
    private String extractDistrictFromAddr(String addr) {
        if (addr == null || addr.isEmpty())
            return null;

        // 예시: "서울특별시 중구 을지로 66" -> "중구"
        String[] parts = addr.split(" ");
        return parts.length > 1 ? parts[1] : null; // 두 번째 요소를 구/군으로 간주
    }

    // 지역명을 간단하게 변환하는 메서드
    private static String getSimpleAreaName(String areaName) {
        if (areaName == null)
            return null;

        switch (areaName.trim()) {
            case "서울특별시", "서울", "서울시":
                return "서울";
            case "부산광역시", "부산", "부산시":
                return "부산";
            case "대구광역시", "대구", "대구시":
                return "대구";
            case "인천광역시", "인천", "인천시":
                return "인천";
            case "광주광역시", "광주", "광주시":
                return "광주";
            case "대전광역시", "대전", "대전시":
                return "대전";
            case "울산광역시", "울산", "울산시":
                return "울산";
            case "세종특별자치시", "세종", "세종시":
                return "세종";
            case "경기도", "경기":
                return "경기";
            case "강원특별자치도", "강원", "강원도":
                return "강원";
            case "충청북도", "충북", "충북도":
                return "충북";
            case "충청남도", "충남", "충남도":
                return "충남";
            case "전북특별자치도", "전북", "전라북도", "전북도":
                return "전북";
            case "전라남도", "전남", "전남도":
                return "전남";
            case "경상북도", "경북", "경북도":
                return "경북";
            case "경상남도", "경남", "경남도":
                return "경남";
            case "제주특별자치도", "제주시", "제주도":
                return "제주";
            default:
                return areaName; // 기본적으로 그대로 반환 (일치하지 않는 경우)
        }
    }

    public static String extractBeforeComma(String address) {
        // 쉼표 기준으로 문자열을 자름
        int index = address.indexOf(',');
        if (index != -1) {
            return address.substring(0, index); // 쉼표 앞의 부분을 반환
        } else {
            return address; // 쉼표가 없으면 전체 주소 반환
        }
    }

    private String getOfficialAreaCode(String areaCode) {
        // 시도명 -> 시도 코드 변환 로직
        Map<String, String> areaMap = new HashMap<>();
        // 시도를 공식 명칭으로 매핑
        areaMap.put("서울", "1");
        areaMap.put("부산", "6");
        areaMap.put("대구", "4");
        areaMap.put("인천", "2");
        areaMap.put("광주", "5");
        areaMap.put("대전", "3");
        areaMap.put("울산", "7");
        areaMap.put("세종", "8");
        areaMap.put("경기", "31");
        areaMap.put("강원", "32");
        areaMap.put("충북", "33");
        areaMap.put("충남", "34");
        areaMap.put("전북", "37");
        areaMap.put("전남", "38");
        areaMap.put("경북", "35");
        areaMap.put("경남", "36");
        areaMap.put("제주", "39");

        return areaMap.getOrDefault(areaCode, areaCode); // 매핑되지 않으면 그대로 반환
    }

    private String getXmlFromUrl(String url) {
        for (int attempt = 1; attempt <= 3; attempt++) {
            try {
                HttpHeaders headers = new HttpHeaders();
                headers.set("User-Agent",
                        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/91.0.4472.124 Safari/537.36");
                headers.set("Accept", "application/xml, text/xml, */*");
                HttpEntity<String> entity = new HttpEntity<>(headers);

                ResponseEntity<String> response = restTemplate.exchange(url, HttpMethod.GET, entity, String.class);
                String body = response.getBody();
                if (hasText(body)) {
                    return body;
                }
                logger.warn("Empty XML response from URL: {}, attempt={}", url, attempt);
            } catch (Exception e) {
                logger.error("Error fetching XML from URL: {}, attempt={}", url, attempt, e);
            }
            sleepBeforeRetry(attempt);
        }
        return "";
    }

    private String fetchFirstHeritageImageUrl(String ccbaAsno, String ccbaKdcd, String ccbaCtcd) {
        try {
            String imageUrl = "https://www.khs.go.kr/cha/SearchImageOpenapi.do?ccbaKdcd="
                    + ccbaKdcd + "&ccbaAsno=" + ccbaAsno + "&ccbaCtcd=" + ccbaCtcd;
            List<ImageDto> imageList = parseHeritageImageXml(getXmlFromUrl(imageUrl));
            return imageList.stream()
                    .map(ImageDto::getImageUrl)
                    .filter(this::hasText)
                    .findFirst()
                    .orElse("");
        } catch (Exception e) {
            logger.error("Error fetching fallback image. ccbaAsno={}", ccbaAsno, e);
            return "";
        }
    }

    private boolean hasUsefulDetail(HeritageDetailDto detail) {
        return detail != null && (hasText(detail.getCcbaMnm1()) || hasText(detail.getImageUrl()));
    }

    private boolean hasText(String value) {
        return value != null && !value.trim().isEmpty();
    }

    public String toThumbnailImageUrl(String imageUrl) {
        return toClientImageUrl(imageUrl, THUMBNAIL_IMAGE_WIDTH);
    }

    private String normalizeImageUrl(String imageUrl) {
        if (!hasText(imageUrl)) {
            return "";
        }
        return imageUrl.trim().replaceFirst("^http://www\\.khs\\.go\\.kr/", "https://www.khs.go.kr/");
    }

    private String normalizeTourImageUrl(String imageUrl) {
        if (!hasText(imageUrl)) {
            return "";
        }
        return imageUrl.trim().replaceFirst("^http://tong\\.visitkorea\\.or\\.kr/", "https://tong.visitkorea.or.kr/");
    }

    private String toClientImageUrl(String imageUrl, int width) {
        if (!hasText(imageUrl)) {
            return "";
        }
        return imageProxyService.toProxyUrl(imageUrl, width);
    }

    private void sleepBeforeRetry(int attempt) {
        try {
            Thread.sleep(150L * attempt);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private <T> T getOrLoad(ConcurrentHashMap<String, CacheEntry<T>> cache, String key, long ttlMillis,
            Supplier<T> loader, Predicate<T> cacheable) {
        long now = System.currentTimeMillis();
        CacheEntry<T> cached = cache.get(key);
        if (cached != null && cached.expiresAtMillis > now) {
            return cached.value;
        }
        if (cached != null) {
            cache.remove(key, cached);
        }

        T loaded = loader.get();
        if (cacheable.test(loaded)) {
            pruneCache(cache);
            cache.put(key, new CacheEntry<>(loaded, now + ttlMillis));
        }
        return loaded;
    }

    private <T> void pruneCache(ConcurrentHashMap<String, CacheEntry<T>> cache) {
        if (cache.size() < CACHE_MAX_ENTRIES) {
            return;
        }

        long now = System.currentTimeMillis();
        cache.entrySet().removeIf(entry -> entry.getValue().expiresAtMillis <= now);

        int removeCount = cache.size() - CACHE_MAX_ENTRIES + 1;
        Iterator<String> iterator = cache.keySet().iterator();
        while (removeCount > 0 && iterator.hasNext()) {
            iterator.next();
            iterator.remove();
            removeCount--;
        }
    }

    private boolean hasItems(List<?> items) {
        return items != null && !items.isEmpty();
    }

    private boolean hasResponseItems(HeritageResponseDto response) {
        return response != null && response.getHeritageItems() != null && !response.getHeritageItems().isEmpty();
    }

    private boolean hasRelatedAttractionItems(Map<String, List<RelatedAttractionDto>> response) {
        return response != null && response.values().stream().anyMatch(this::hasItems);
    }

    private String cacheKey(Object... parts) {
        return Arrays.stream(parts)
                .map(part -> part == null ? "" : String.valueOf(part).trim())
                .collect(Collectors.joining(":"));
    }

    private static class CacheEntry<T> {
        private final T value;
        private final long expiresAtMillis;

        private CacheEntry(T value, long expiresAtMillis) {
            this.value = value;
            this.expiresAtMillis = expiresAtMillis;
        }
    }
}
