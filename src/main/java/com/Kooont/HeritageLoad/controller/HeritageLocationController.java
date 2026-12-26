package com.Kooont.HeritageLoad.controller;

import com.Kooont.HeritageLoad.dto.HeritageLocationsResponseDto;
import com.Kooont.HeritageLoad.service.HeritageLocationService;
import com.Kooont.HeritageLoad.service.HeritageService;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

@RestController
@RequestMapping("/api/v1/heritage")
public class HeritageLocationController {

    static final int MAX_THUMBNAIL_IDS = 30;
    private static final int THUMBNAIL_TIMEOUT_SECONDS = 15;
    // 앱이 보내는 id 형식: {ccbaKdcd}-{ccbaAsno}-{ccbaCtcd}  예) 11-0000010000000-11
    private static final Pattern ID_PATTERN = Pattern.compile("[0-9A-Za-z]{1,4}-[0-9A-Za-z]{1,20}-[0-9A-Za-z]{1,4}");

    private final HeritageLocationService locationService;
    private final HeritageService heritageService;
    private final ExecutorService thumbnailExecutor = Executors.newFixedThreadPool(4);

    public HeritageLocationController(HeritageLocationService locationService, HeritageService heritageService) {
        this.locationService = locationService;
        this.heritageService = heritageService;
    }

    /**
     * 좌표가 있는 국보·보물·사적 전체 목록. 앱이 받아 두고 거리를 기기에서 계산한다.
     * include=nature를 붙이면 명승·천연기념물도 넣어 준다. (1.3.0 뒤에 나온 앱부터 쓴다)
     * ETag를 주므로 앱은 If-None-Match로 바뀌었을 때만 다시 받는다. (같으면 Spring이 304로 응답)
     */
    @GetMapping(value = "/locations", produces = "application/json")
    public ResponseEntity<HeritageLocationsResponseDto> getLocations(@RequestParam(required = false) String include) {
        HeritageLocationService.Snapshot snapshot = "nature".equals(include)
                ? locationService.getSnapshotWithNature()
                : locationService.getSnapshot();
        if (snapshot == null) {
            locationService.refreshAsync();
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .header("Retry-After", "30")
                    .cacheControl(CacheControl.noStore())
                    .build();
        }
        return ResponseEntity.ok()
                .eTag(snapshot.etag())
                .cacheControl(CacheControl.maxAge(1, TimeUnit.HOURS).cachePublic())
                .body(snapshot.body());
    }

    /**
     * 목록 카드에 쓸 대표 이미지 주소를 한 번에 조회한다.
     * ids: 쉼표로 구분한 {ccbaKdcd}-{ccbaAsno}-{ccbaCtcd}, 최대 30개. 이미지가 없는 항목은 결과에서 빠진다.
     */
    @GetMapping(value = "/thumbnails", produces = "application/json")
    public ResponseEntity<Map<String, String>> getThumbnails(@RequestParam String ids) {
        List<String> idList = Arrays.stream(ids.split(","))
                .map(String::trim)
                .filter(id -> !id.isEmpty())
                .distinct()
                .toList();
        if (idList.isEmpty() || idList.size() > MAX_THUMBNAIL_IDS
                || !idList.stream().allMatch(id -> ID_PATTERN.matcher(id).matches())) {
            return ResponseEntity.badRequest().build();
        }

        Map<String, CompletableFuture<String>> futures = new LinkedHashMap<>();
        for (String id : idList) {
            String[] parts = id.split("-");
            futures.put(id, CompletableFuture.supplyAsync(
                    () -> heritageService.fetchThumbnailUrl(parts[1], parts[0], parts[2]), thumbnailExecutor));
        }

        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(THUMBNAIL_TIMEOUT_SECONDS);
        Map<String, String> result = new LinkedHashMap<>();
        futures.forEach((id, future) -> {
            try {
                long remaining = Math.max(0, deadline - System.nanoTime());
                String url = future.get(remaining, TimeUnit.NANOSECONDS);
                if (url != null) {
                    result.put(id, url);
                }
            } catch (Exception ignored) {
                // 한 항목이 실패해도 나머지는 돌려준다. 앱은 이미지가 없으면 기본 이미지를 보여준다.
            }
        });
        return ResponseEntity.ok()
                .cacheControl(CacheControl.maxAge(1, TimeUnit.HOURS).cachePublic())
                .body(result);
    }
}
