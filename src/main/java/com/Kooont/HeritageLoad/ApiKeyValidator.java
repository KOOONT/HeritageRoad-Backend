package com.Kooont.HeritageLoad;

import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 필수 API 키가 설정되지 않은 채로 서버가 뜨는 것을 막는다.
 * 키가 비어 있으면 외부 API 호출이 조용히 실패해 빈 화면만 내려가므로, 시작 시점에 바로 실패시킨다.
 */
@Component
public class ApiKeyValidator implements InitializingBean {

    private final String dataKey;
    private final String kakaoApiKey;

    public ApiKeyValidator(@Value("${data-key:}") String dataKey,
                           @Value("${kakao-api-key:}") String kakaoApiKey) {
        this.dataKey = dataKey;
        this.kakaoApiKey = kakaoApiKey;
    }

    @Override
    public void afterPropertiesSet() {
        List<String> missing = new ArrayList<>();
        if (isBlank(dataKey)) {
            missing.add("DATA_GO_KR_API_KEY (data-key)");
        }
        if (isBlank(kakaoApiKey)) {
            missing.add("KAKAO_API_KEY (kakao-api-key)");
        }
        if (!missing.isEmpty()) {
            throw new IllegalStateException("Required API keys are not configured: " + String.join(", ", missing)
                    + ". Set them as environment variables or in application-API-KEY.properties for local development.");
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
