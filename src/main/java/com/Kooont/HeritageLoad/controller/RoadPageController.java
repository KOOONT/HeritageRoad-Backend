package com.Kooont.HeritageLoad.controller;

import com.Kooont.HeritageLoad.dto.HeritageLocationDto;
import com.Kooont.HeritageLoad.service.HeritageLocationService;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * "나만의 국보로드" 공유 링크.
 *
 * 링크 형식: https://api.heritageload.store/road?t={코스 이름}&ids={kdcd-asno-ctcd},{...}
 * 코스 내용이 링크 안에 모두 들어 있어서 서버에 아무것도 저장하지 않는다.
 *
 * 앱이 설치된 iPhone에서는 유니버설 링크로 앱이 바로 열리고, 앱이 코스를 보여준다.
 * 앱이 없거나 유니버설 링크가 동작하지 않는 곳(일부 메신저의 인앱 브라우저 등)에서는
 * 이 컨트롤러가 만든 웹 페이지가 열린다. 페이지에는 코스 목록, 앱에서 열기, 앱스토어 버튼이 있다.
 */
@RestController
public class RoadPageController {

    static final int MAX_STOPS = 20;
    static final int MAX_TITLE_LENGTH = 40;
    static final String APP_ID = "TZPPZDYCQY.com.kooont.heritageroad";
    static final String APP_STORE_URL = "https://apps.apple.com/app/id6785554395";
    static final String APP_SCHEME = "heritage-road";

    // {ccbaKdcd}-{ccbaAsno}-{ccbaCtcd}  예) 11-0000010000000-11
    private static final Pattern ID_PATTERN = Pattern.compile("[0-9A-Za-z]{1,4}-[0-9A-Za-z]{1,20}-[0-9A-Za-z]{1,4}");

    private static final String AASA = """
            {
              "applinks": {
                "apps": [],
                "details": [
                  {
                    "appID": "%1$s",
                    "appIDs": ["%1$s"],
                    "paths": ["/road", "/road/*"],
                    "components": [{ "/": "/road" }, { "/": "/road/*" }]
                  }
                ]
              }
            }
            """.formatted(APP_ID);

    private final HeritageLocationService locationService;

    public RoadPageController(HeritageLocationService locationService) {
        this.locationService = locationService;
    }

    /** iOS가 유니버설 링크를 확인할 때 받아 가는 파일. 리다이렉트 없이 JSON으로 내려야 한다. */
    @GetMapping({"/.well-known/apple-app-site-association", "/apple-app-site-association"})
    public ResponseEntity<String> appleAppSiteAssociation() {
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_JSON)
                .cacheControl(CacheControl.maxAge(1, TimeUnit.HOURS).cachePublic())
                .body(AASA);
    }

    @GetMapping(value = "/road", produces = "text/html;charset=UTF-8")
    public ResponseEntity<String> roadPage(@RequestParam(name = "t", required = false) String title,
                                           @RequestParam(name = "ids", required = false) String ids) {
        List<String> idList = parseIds(ids);
        String cleanTitle = cleanTitle(title);

        Map<String, HeritageLocationDto> byId = locationsById();
        List<HeritageLocationDto> stops = new ArrayList<>();
        for (String id : idList) {
            HeritageLocationDto stop = byId.get(id);
            if (stop != null) {
                stops.add(stop);
            }
        }

        String appLink = APP_SCHEME + "://road?t=" + encode(cleanTitle) + "&ids=" + encode(String.join(",", idList));
        return ResponseEntity.ok()
                .cacheControl(CacheControl.maxAge(10, TimeUnit.MINUTES).cachePublic())
                .body(render(cleanTitle, stops, idList.size(), appLink));
    }

    /** 형식이 맞는 id만, 중복 없이, 최대 MAX_STOPS개. */
    static List<String> parseIds(String ids) {
        if (ids == null || ids.isBlank()) {
            return List.of();
        }
        return Arrays.stream(ids.split(","))
                .map(String::trim)
                .filter(id -> ID_PATTERN.matcher(id).matches())
                .distinct()
                .limit(MAX_STOPS)
                .toList();
    }

    static String cleanTitle(String title) {
        if (title == null) {
            return "나만의 국보로드";
        }
        String trimmed = title.replaceAll("\\p{Cntrl}", " ").strip();
        if (trimmed.isEmpty()) {
            return "나만의 국보로드";
        }
        return trimmed.codePointCount(0, trimmed.length()) > MAX_TITLE_LENGTH
                ? trimmed.substring(0, trimmed.offsetByCodePoints(0, MAX_TITLE_LENGTH))
                : trimmed;
    }

    private Map<String, HeritageLocationDto> locationsById() {
        HeritageLocationService.Snapshot snapshot = locationService.getSnapshotWithNature();
        if (snapshot == null) {
            locationService.refreshAsync();
            return Map.of();
        }
        Map<String, HeritageLocationDto> map = new HashMap<>();
        for (HeritageLocationDto item : snapshot.body().items()) {
            map.put(item.kdcd() + "-" + item.asno() + "-" + item.ctcd(), item);
        }
        return map;
    }

    private static String render(String title, List<HeritageLocationDto> stops, int requested, String appLink) {
        String description = stops.isEmpty()
                ? "Heritage Road 앱에서 국가유산 코스를 확인해 보세요."
                : stops.size() + "곳 · " + stops.stream().map(HeritageLocationDto::name).limit(4)
                .collect(Collectors.joining(" → ")) + (stops.size() > 4 ? " …" : "");

        StringBuilder list = new StringBuilder();
        for (int i = 0; i < stops.size(); i++) {
            HeritageLocationDto stop = stops.get(i);
            String region = (stop.city() + " " + stop.district()).strip();
            String mapUrl = "https://map.kakao.com/link/map/" + encode(stop.name()) + "," + stop.lat() + "," + stop.lng();
            list.append("""
                    <li>
                      <span class="num">%d</span>
                      <div class="body">
                        <div class="name">%s</div>
                        <div class="meta">%s · %s</div>
                      </div>
                      <a class="map" href="%s">지도</a>
                    </li>
                    """.formatted(i + 1, escape(stop.name()), escape(stop.kind()), escape(region), escape(mapUrl)));
        }
        String missing = requested > stops.size() && !stops.isEmpty()
                ? "<p class=\"note\">일부 장소는 앱에서 확인할 수 있어요.</p>"
                : "";
        String listHtml = stops.isEmpty()
                ? "<p class=\"note\">코스 정보를 불러오지 못했어요. 앱에서 열어 확인해 주세요.</p>"
                : "<ol>" + list + "</ol>" + missing;

        return """
                <!doctype html>
                <html lang="ko">
                  <head>
                    <meta charset="utf-8" />
                    <meta name="viewport" content="width=device-width, initial-scale=1" />
                    <meta name="robots" content="noindex" />
                    <title>%1$s · 국보로드</title>
                    <meta property="og:type" content="website" />
                    <meta property="og:site_name" content="Heritage Road" />
                    <meta property="og:title" content="%1$s · 국보로드" />
                    <meta property="og:description" content="%2$s" />
                    <meta name="description" content="%2$s" />
                    <meta name="apple-itunes-app" content="app-id=6785554395" />
                    <style>
                      body { margin: 0; color: #242424; background: #f4f5f7;
                        font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", sans-serif; line-height: 1.5; }
                      main { max-width: 560px; margin: 0 auto; padding: 28px 16px 40px; }
                      .label { color: #01929f; font-size: 13px; font-weight: 700; margin: 0; }
                      h1 { font-size: 24px; margin: 4px 0 4px; word-break: keep-all; }
                      .count { color: #6b7280; font-size: 14px; margin: 0 0 18px; }
                      ol { list-style: none; padding: 0; margin: 0; background: #fff; border-radius: 14px; }
                      li { display: flex; align-items: center; gap: 12px; padding: 14px 16px; border-bottom: 1px solid #eef0f2; }
                      li:last-child { border-bottom: none; }
                      .num { flex: none; width: 26px; height: 26px; border-radius: 13px; background: #03CBDD; color: #fff;
                        font-size: 13px; font-weight: 700; display: flex; align-items: center; justify-content: center; }
                      .body { flex: 1; min-width: 0; }
                      .name { font-size: 16px; font-weight: 600; word-break: keep-all; }
                      .meta { color: #6b7280; font-size: 13px; }
                      .map { flex: none; color: #01929f; font-size: 14px; text-decoration: none; }
                      .note { color: #6b7280; font-size: 14px; }
                      .buttons { display: flex; flex-direction: column; gap: 10px; margin-top: 22px; }
                      .button { display: block; text-align: center; padding: 14px; border-radius: 12px;
                        font-size: 16px; font-weight: 700; text-decoration: none; }
                      .primary { background: #03CBDD; color: #fff; }
                      .secondary { background: #fff; color: #242424; border: 1px solid #d9dde2; }
                      footer { color: #9ca3af; font-size: 12px; margin-top: 24px; text-align: center; }
                      @media (prefers-color-scheme: dark) {
                        body { background: #000; color: #f3f4f6; }
                        ol, .secondary { background: #1c1c1e; color: #f3f4f6; border-color: #2c2c2e; }
                        li { border-color: #2c2c2e; }
                      }
                    </style>
                  </head>
                  <body>
                    <main>
                      <p class="label">나만의 국보로드</p>
                      <h1>%1$s</h1>
                      <p class="count">%3$s</p>
                      %4$s
                      <div class="buttons">
                        <a class="button primary" href="%5$s">앱에서 코스 열기</a>
                        <a class="button secondary" href="%6$s">앱스토어에서 Heritage Road 받기</a>
                      </div>
                      <footer>자료 출처: 국가유산청</footer>
                    </main>
                  </body>
                </html>
                """.formatted(
                escape(title),
                escape(description),
                stops.isEmpty() ? "" : stops.size() + "곳을 순서대로 둘러보는 코스예요.",
                listHtml,
                escape(appLink),
                APP_STORE_URL);
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    static String escape(String value) {
        if (value == null) {
            return "";
        }
        StringBuilder out = new StringBuilder(value.length());
        for (char c : value.toCharArray()) {
            switch (c) {
                case '&' -> out.append("&amp;");
                case '<' -> out.append("&lt;");
                case '>' -> out.append("&gt;");
                case '"' -> out.append("&quot;");
                case '\'' -> out.append("&#39;");
                default -> out.append(c);
            }
        }
        return out.toString();
    }
}
