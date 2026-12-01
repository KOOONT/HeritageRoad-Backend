package com.Kooont.HeritageLoad.service;

import org.springframework.http.HttpStatus;

/**
 * 이미지 프록시 실패. 잘못된 요청(400)과 원본 서버 문제(502)를 구분해
 * 클라이언트가 재시도 여부를 판단할 수 있게 한다.
 * 기존 호출부의 IllegalArgumentException 처리와 호환되도록 상속한다.
 */
public class ImageProxyException extends IllegalArgumentException {
    private final HttpStatus status;

    public ImageProxyException(HttpStatus status, String message) {
        super(message);
        this.status = status;
    }

    public ImageProxyException(HttpStatus status, String message, Throwable cause) {
        super(message, cause);
        this.status = status;
    }

    public HttpStatus getStatus() {
        return status;
    }
}
