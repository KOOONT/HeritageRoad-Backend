package com.Kooont.HeritageLoad.service;

import com.Kooont.HeritageLoad.dto.HeritageLocationDto;
import com.Kooont.HeritageLoad.dto.HeritageLocationsResponseDto;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;

/**
 * 국보·보물·사적의 좌표 목록을 국가유산청 API에서 모아 메모리에 들고 있는다.
 * 명승·천연기념물까지 넣은 목록은 따로 둔다. 1.2.0 이하 앱은 두 종목을 모르므로, 요청한 앱에만 준다.
 * 하루 한 번 새로 받고, 새로 받기에 실패하면 이전 목록을 그대로 쓴다.
 */
@Service
public class HeritageLocationService {

    private static final Logger logger = LoggerFactory.getLogger(HeritageLocationService.class);

    /** 국보, 보물, 사적 */
    static final List<String> KINDS = List.of("11", "12", "13");
    /** 명승, 천연기념물 */
    static final List<String> NATURE_KINDS = List.of("15", "16");

    private static final String LIST_URL = "https://www.khs.go.kr/cha/SearchKindOpenapiList.do";
    private static final String BROWSER_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/91.0.4472.124 Safari/537.36";
    private static final int PAGE_UNIT = 500;
    private static final int MAX_PAGES = 20;

    // 대한민국 영역 밖 좌표(0,0 등)는 위치가 없는 것으로 본다.
    private static final double MIN_LAT = 33.0;
    private static final double MAX_LAT = 39.0;
    private static final double MIN_LNG = 124.0;
    private static final double MAX_LNG = 132.0;

    private final Function<String, String> xmlFetcher;
    private final AtomicBoolean refreshing = new AtomicBoolean(false);
    private volatile Snapshot snapshot;
    /** 마지막으로 받은 명승·천연기념물. 아직 받지 못했으면 null. (refresh 안에서만 쓴다) */
    private Loaded nature;
    private volatile Snapshot natureSnapshot;

    @Value("${heritage-locations.refresh-on-startup:true}")
    private boolean refreshOnStartup = true;

    @Autowired
    public HeritageLocationService(RestTemplate restTemplate) {
        this(url -> fetchXml(restTemplate, url));
    }

    HeritageLocationService(Function<String, String> xmlFetcher) {
        this.xmlFetcher = xmlFetcher;
    }

    /** 국보·보물·사적. 아직 한 번도 불러오지 못했으면 null. */
    public Snapshot getSnapshot() {
        return snapshot;
    }

    /** 명승·천연기념물까지 넣은 목록. 두 종목을 아직 받지 못했으면 국보·보물·사적만 준다. */
    public Snapshot getSnapshotWithNature() {
        Snapshot current = natureSnapshot;
        return current != null ? current : snapshot;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void refreshOnStartup() {
        if (refreshOnStartup) {
            refreshAsync();
        }
    }

    /** 첫 요청 때 목록이 비어 있으면 백그라운드로 다시 받는다. 이미 받는 중이면 아무 것도 하지 않는다. */
    public void refreshAsync() {
        CompletableFuture.runAsync(this::refresh);
    }

    @Scheduled(cron = "0 30 4 * * *", zone = "Asia/Seoul")
    public void refresh() {
        if (!refreshing.compareAndSet(false, true)) {
            return;
        }
        try {
            long started = System.currentTimeMillis();
            Loaded base = loadKinds(KINDS);
            if (base == null) {
                return;
            }
            snapshot = snapshotOf(base);

            // 명승·천연기념물을 받지 못해도 국보·보물·사적은 새 목록으로 바꾼다.
            Loaded newNature = loadKinds(NATURE_KINDS);
            if (newNature != null) {
                nature = newNature;
            }
            if (nature != null) {
                natureSnapshot = snapshotOf(base.plus(nature));
            }
            logger.info("Heritage locations refreshed: {} items with coordinates, totals={}, nature={}, {}ms",
                    base.items.size(), base.totals, nature == null ? "none" : nature.totals,
                    System.currentTimeMillis() - started);
        } catch (Exception e) {
            logger.warn("Heritage locations refresh failed; keeping previous list", e);
        } finally {
            refreshing.set(false);
        }
    }

    /** 여러 종목을 모두 받는다. 하나라도 실패하면 null. */
    private Loaded loadKinds(List<String> kinds) {
        Map<String, Integer> totals = new LinkedHashMap<>();
        List<HeritageLocationDto> items = new ArrayList<>();
        for (String kind : kinds) {
            KindResult result = loadKind(kind);
            if (result == null) {
                logger.warn("Heritage locations refresh failed for kind {}; keeping previous list", kind);
                return null;
            }
            totals.put(kind, result.total);
            items.addAll(result.items);
        }
        return new Loaded(totals, items);
    }

    private static Snapshot snapshotOf(Loaded loaded) throws NoSuchAlgorithmException {
        String generatedAt = OffsetDateTime.now(ZoneId.of("Asia/Seoul")).withNano(0).toString();
        return new Snapshot(new HeritageLocationsResponseDto(generatedAt, Map.copyOf(loaded.totals),
                List.copyOf(loaded.items)), etagOf(loaded.totals, loaded.items));
    }

    /** 한 종목의 모든 페이지를 받는다. 하나라도 실패하거나 개수가 맞지 않으면 null. */
    private KindResult loadKind(String kind) {
        List<HeritageLocationDto> items = new ArrayList<>();
        int total = -1;
        int fetched = 0;
        for (int page = 1; page <= MAX_PAGES; page++) {
            String url = LIST_URL + "?pageUnit=" + PAGE_UNIT + "&pageIndex=" + page + "&ccbaCncl=N&ccbaKdcd=" + kind;
            ParsedPage parsed = parsePage(xmlFetcher.apply(url));
            if (parsed == null) {
                return null;
            }
            if (total < 0) {
                total = parsed.total;
            }
            fetched += parsed.itemCount;
            items.addAll(parsed.locations);
            if (parsed.itemCount == 0 || fetched >= total) {
                break;
            }
        }
        if (total <= 0 || fetched < total) {
            logger.warn("Heritage locations for kind {} incomplete: fetched {} of {}", kind, fetched, total);
            return null;
        }
        return new KindResult(total, items);
    }

    /** 목록 XML 한 페이지를 읽는다. XML이 깨졌으면 null. */
    static ParsedPage parsePage(String xml) {
        if (xml == null || xml.isBlank()) {
            return null;
        }
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            Document document = factory.newDocumentBuilder().parse(new InputSource(new StringReader(xml)));
            Element root = document.getDocumentElement();

            int total = parseIntOrDefault(text(root, "totalCnt"), -1);
            if (total < 0) {
                return null;
            }

            NodeList nodes = root.getElementsByTagName("item");
            List<HeritageLocationDto> locations = new ArrayList<>();
            for (int i = 0; i < nodes.getLength(); i++) {
                HeritageLocationDto location = toLocation((Element) nodes.item(i));
                if (location != null) {
                    locations.add(location);
                }
            }
            return new ParsedPage(total, nodes.getLength(), locations);
        } catch (Exception e) {
            logger.warn("Failed to parse heritage list XML", e);
            return null;
        }
    }

    private static HeritageLocationDto toLocation(Element item) {
        String asno = text(item, "ccbaAsno");
        String kdcd = text(item, "ccbaKdcd");
        String ctcd = text(item, "ccbaCtcd");
        String name = text(item, "ccbaMnm1");
        if (asno.isEmpty() || kdcd.isEmpty() || ctcd.isEmpty() || name.isEmpty()) {
            return null;
        }
        double lat = parseDoubleOrDefault(text(item, "latitude"), 0);
        double lng = parseDoubleOrDefault(text(item, "longitude"), 0);
        if (lat < MIN_LAT || lat > MAX_LAT || lng < MIN_LNG || lng > MAX_LNG) {
            return null;
        }
        return new HeritageLocationDto(kdcd, asno, ctcd, name, text(item, "ccmaName"), text(item, "ccbaCtcdNm"),
                text(item, "ccsiName"), round6(lat), round6(lng));
    }

    private static String text(Element parent, String tag) {
        NodeList nodes = parent.getElementsByTagName(tag);
        if (nodes.getLength() == 0) {
            return "";
        }
        Node node = nodes.item(0);
        return node == null ? "" : node.getTextContent().trim();
    }

    private static int parseIntOrDefault(String value, int defaultValue) {
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    private static double parseDoubleOrDefault(String value, double defaultValue) {
        try {
            return Double.parseDouble(value);
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    private static double round6(double value) {
        return Math.round(value * 1_000_000d) / 1_000_000d;
    }

    private static String etagOf(Map<String, Integer> totals, List<HeritageLocationDto> items)
            throws NoSuchAlgorithmException {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        digest.update(totals.toString().getBytes(StandardCharsets.UTF_8));
        for (HeritageLocationDto item : items) {
            digest.update(item.toString().getBytes(StandardCharsets.UTF_8));
        }
        // 약한 ETag(W/)여야 Tomcat이 응답을 gzip으로 압축한다. (강한 ETag가 있으면 압축하지 않음)
        return "W/\"" + HexFormat.of().formatHex(digest.digest(), 0, 16) + "\"";
    }

    private static String fetchXml(RestTemplate restTemplate, String url) {
        for (int attempt = 1; attempt <= 3; attempt++) {
            try {
                HttpHeaders headers = new HttpHeaders();
                // HeritageService와 같은 브라우저 User-Agent를 쓴다. (기본 Java User-Agent는 막힐 수 있음)
                headers.set("User-Agent", BROWSER_USER_AGENT);
                headers.set("Accept", "application/xml, text/xml, */*");
                String body = restTemplate.exchange(url, HttpMethod.GET, new HttpEntity<>(headers), String.class)
                        .getBody();
                if (body != null && !body.isBlank()) {
                    return body;
                }
            } catch (Exception e) {
                logger.warn("Failed to fetch heritage list: {}, attempt={}", url, attempt, e);
            }
            try {
                Thread.sleep(500L * attempt);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return "";
            }
        }
        return "";
    }

    public record Snapshot(HeritageLocationsResponseDto body, String etag) {
    }

    record ParsedPage(int total, int itemCount, List<HeritageLocationDto> locations) {
    }

    /** 종목별 전체 수(종목 순서대로)와 좌표가 있는 항목 */
    private record Loaded(Map<String, Integer> totals, List<HeritageLocationDto> items) {
        Loaded plus(Loaded other) {
            Map<String, Integer> allTotals = new LinkedHashMap<>(totals);
            allTotals.putAll(other.totals);
            List<HeritageLocationDto> allItems = new ArrayList<>(items);
            allItems.addAll(other.items);
            return new Loaded(allTotals, allItems);
        }
    }

    private record KindResult(int total, List<HeritageLocationDto> items) {
    }
}
