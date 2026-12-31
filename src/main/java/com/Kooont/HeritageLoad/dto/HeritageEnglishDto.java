package com.Kooont.HeritageLoad.dto;

import lombok.Data;

import java.util.List;

/** 국가유산청이 제공하는 영어 정보. 영어가 없는 값은 빈 문자열이다. */
@Data
public class HeritageEnglishDto {
    private String name;
    private String content;
    private String address;
    private String era;
    private String quantity;
    private String admin;
    private List<String> categories;
}
