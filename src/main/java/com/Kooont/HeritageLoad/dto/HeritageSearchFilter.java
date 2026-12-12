package com.Kooont.HeritageLoad.dto;

/**
 * 국가유산 검색 조건. 빈 값은 그 조건으로 거르지 않는다는 뜻이다.
 *
 * @param name   이름 (ccbaMnm1)
 * @param region 시도 코드 (ccbaCtcd)
 * @param era    시대 코드 (ccbaPcd1). 예: 30 고려시대, 40 조선시대
 * @param kind   종목 코드 (ccbaKdcd). 예: 11 국보, 12 보물, 13 사적
 */
public record HeritageSearchFilter(String name, String region, String era, String kind) {

    public HeritageSearchFilter {
        name = name == null ? "" : name;
        region = region == null ? "" : region;
        era = era == null ? "" : era;
        kind = kind == null ? "" : kind;
    }

    public static HeritageSearchFilter of(String name, String region) {
        return new HeritageSearchFilter(name, region, "", "");
    }
}
