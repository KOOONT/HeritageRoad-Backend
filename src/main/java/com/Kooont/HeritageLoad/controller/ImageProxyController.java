package com.Kooont.HeritageLoad.controller;

import com.Kooont.HeritageLoad.service.ImageProxyException;
import com.Kooont.HeritageLoad.service.ImageProxyService;
import com.Kooont.HeritageLoad.service.ImageProxyService.ProxiedImage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.concurrent.TimeUnit;

@RestController
@RequestMapping("/api")
public class ImageProxyController {
    private static final Logger logger = LoggerFactory.getLogger(ImageProxyController.class);

    private final ImageProxyService imageProxyService;

    public ImageProxyController(ImageProxyService imageProxyService) {
        this.imageProxyService = imageProxyService;
    }

    @GetMapping("/image-proxy")
    public ResponseEntity<byte[]> proxyImage(@RequestParam("url") String imageUrl,
                                             @RequestParam(value = "w", required = false) Integer width) {
        ProxiedImage image = imageProxyService.getImage(imageUrl, width);
        return ResponseEntity.ok()
                .contentType(image.contentType())
                .cacheControl(CacheControl.maxAge(7, TimeUnit.DAYS).cachePublic())
                .header(HttpHeaders.VARY, "Accept")
                .body(image.bytes());
    }

    /**
     * 실패 응답은 캐시되지 않게 해서(no-store) 앱이 다시 요청하면 새로 받아올 수 있게 한다.
     * 예전에는 모든 실패가 500으로 내려가 원인(잘못된 요청 / 원본 서버 문제)을 구분할 수 없었다.
     */
    @ExceptionHandler(ImageProxyException.class)
    public ResponseEntity<String> handleImageProxyException(ImageProxyException e) {
        logger.warn("Image proxy failed. status={}, reason={}", e.getStatus().value(), e.getMessage());
        return ResponseEntity.status(e.getStatus())
                .cacheControl(CacheControl.noStore())
                .contentType(MediaType.TEXT_PLAIN)
                .body(e.getMessage());
    }
}
