package com.Kooont.HeritageLoad.dto;

/**
 * "내 주변 국가유산"에 쓰는 좌표 목록의 한 항목.
 * 앱이 이 목록을 받아 두고 거리를 기기에서 직접 계산한다. (사용자 위치를 서버로 보내지 않기 위해)
 * 상세 화면으로 이동할 때 kdcd/asno/ctcd를 그대로 쓴다.
 */
public record HeritageLocationDto(
        String kdcd,
        String asno,
        String ctcd,
        String name,
        String kind,
        String city,
        String district,
        double lat,
        double lng) {
}
