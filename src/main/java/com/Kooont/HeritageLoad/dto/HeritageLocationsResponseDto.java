package com.Kooont.HeritageLoad.dto;

import java.util.List;
import java.util.Map;

/**
 * @param generatedAt 목록을 만든 시각 (ISO-8601)
 * @param totals      종목 코드별 전체 개수 (좌표가 없는 항목 포함). 예: {"11": 369}
 * @param items       좌표가 있는 항목만
 */
public record HeritageLocationsResponseDto(
        String generatedAt,
        Map<String, Integer> totals,
        List<HeritageLocationDto> items) {
}
