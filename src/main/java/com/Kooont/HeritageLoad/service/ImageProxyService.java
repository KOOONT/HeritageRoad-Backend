package com.Kooont.HeritageLoad.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

import javax.imageio.ImageIO;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class ImageProxyService {
    private static final long CACHE_TTL_MILLIS = 12L * 60 * 60 * 1000;
    private static final int CACHE_MAX_ENTRIES = 700;
    // 국가유산청 원본 중 9MB가 넘는 고해상도 사진이 있어 8MB 제한으로는 항상 실패했다.
    private static final int MAX_IMAGE_BYTES = 25 * 1024 * 1024;
    // 축소에 실패해 원본을 그대로 내보내는 큰 이미지는 메모리 캐시에 넣지 않는다.
    private static final int MAX_CACHEABLE_BYTES = 2 * 1024 * 1024;
    private static final int FETCH_ATTEMPTS = 3;
    private static final long RETRY_BACKOFF_MILLIS = 300;
    private static final Logger logger = LoggerFactory.getLogger(ImageProxyService.class);
    private static final int MIN_WIDTH = 80;
    private static final int MAX_WIDTH = 1200;
    private static final Set<String> ALLOWED_HOSTS = Set.of(
            "www.khs.go.kr",
            "khs.go.kr",
            "tong.visitkorea.or.kr");

    private final RestTemplate restTemplate;
    private final ConcurrentHashMap<String, CacheEntry> cache = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, CompletableFuture<ProxiedImage>> inFlight = new ConcurrentHashMap<>();

    @Value("${app.public-base-url:https://api.heritageload.store}")
    private String publicBaseUrl;

    public ImageProxyService(RestTemplate restTemplate) {
        this.restTemplate = restTemplate;
    }

    public ProxiedImage getImage(String rawUrl, Integer requestedWidth) {
        String normalizedUrl = normalizeAndValidate(rawUrl);
        int width = normalizeWidth(requestedWidth);
        String cacheKey = normalizedUrl + "|w=" + width;
        long now = Instant.now().toEpochMilli();
        CacheEntry cached = cache.get(cacheKey);
        if (cached != null && cached.expiresAtMillis > now) {
            return cached.image;
        }

        if (cached != null) {
            cache.remove(cacheKey, cached);
        }

        // 같은 이미지가 동시에 여러 번 요청되면(프리페치 + 화면 표시 등) 원본 서버에는 한 번만 요청한다.
        CompletableFuture<ProxiedImage> loading = new CompletableFuture<>();
        CompletableFuture<ProxiedImage> existing = inFlight.putIfAbsent(cacheKey, loading);
        if (existing != null) {
            return awaitInFlight(existing);
        }

        try {
            ProxiedImage image = loadImage(normalizedUrl, width);
            if (image.bytes().length <= MAX_CACHEABLE_BYTES) {
                pruneCache();
                cache.put(cacheKey, new CacheEntry(image, now + CACHE_TTL_MILLIS));
            }
            loading.complete(image);
            return image;
        } catch (RuntimeException e) {
            loading.completeExceptionally(e);
            throw e;
        } finally {
            inFlight.remove(cacheKey, loading);
        }
    }

    private ProxiedImage awaitInFlight(CompletableFuture<ProxiedImage> inFlightLoad) {
        try {
            return inFlightLoad.join();
        } catch (CompletionException e) {
            if (e.getCause() instanceof RuntimeException cause) {
                throw cause;
            }
            throw new ImageProxyException(HttpStatus.BAD_GATEWAY, "Failed to fetch image", e);
        }
    }

    public void warmImages(List<String> imageUrls, Integer requestedWidth, int limit) {
        if (imageUrls == null || imageUrls.isEmpty() || limit <= 0) {
            return;
        }

        imageUrls.stream()
                .filter(Objects::nonNull)
                .filter(url -> !url.isBlank())
                .limit(limit)
                .forEach(url -> {
                    try {
                        getImage(url, requestedWidth);
                    } catch (IllegalArgumentException ignored) {
                        // Cache warming is best effort and must not affect API startup.
                    }
                });
    }

    public String toProxyUrl(String rawUrl, Integer requestedWidth) {
        if (rawUrl == null || rawUrl.isBlank()) {
            return "";
        }

        try {
            String normalizedUrl = normalizeAndValidate(sourceUrlForProxy(rawUrl));
            int width = normalizeWidth(requestedWidth);
            String encodedUrl = URLEncoder.encode(normalizedUrl, StandardCharsets.UTF_8);
            return normalizedPublicBaseUrl() + "/api/image-proxy?url=" + encodedUrl + "&w=" + width;
        } catch (IllegalArgumentException e) {
            return rawUrl.trim();
        }
    }

    private ProxiedImage loadImage(String imageUrl, int width) {
        URI uri;
        try {
            uri = new URI(imageUrl);
        } catch (URISyntaxException e) {
            throw new ImageProxyException(HttpStatus.BAD_REQUEST, "Image URL is invalid", e);
        }

        HttpHeaders headers = new HttpHeaders();
        headers.set(HttpHeaders.USER_AGENT,
                "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15");
        headers.set(HttpHeaders.ACCEPT, "image/avif,image/webp,image/apng,image/svg+xml,image/*,*/*;q=0.8");

        // 원본 서버(khs.go.kr)는 간헐적으로 연결을 끊거나 빈 응답을 준다. 일시적 오류는 짧게 재시도한다.
        RuntimeException lastError = null;
        for (int attempt = 1; attempt <= FETCH_ATTEMPTS; attempt++) {
            try {
                ResponseEntity<byte[]> response = restTemplate.exchange(uri, HttpMethod.GET,
                        new HttpEntity<>(headers), byte[].class);

                byte[] body = response.getBody();
                if (body == null || body.length == 0) {
                    lastError = new ImageProxyException(HttpStatus.BAD_GATEWAY, "Image response is empty");
                } else if (body.length > MAX_IMAGE_BYTES) {
                    throw new ImageProxyException(HttpStatus.BAD_GATEWAY,
                            "Image response is too large: " + body.length + " bytes");
                } else {
                    return resizeIfPossible(body, width, response.getHeaders().getContentType());
                }
            } catch (HttpClientErrorException e) {
                // 404 등 4xx는 다시 요청해도 같으므로 재시도하지 않는다.
                throw new ImageProxyException(HttpStatus.BAD_GATEWAY,
                        "Upstream image is not available: " + e.getStatusCode(), e);
            } catch (RestClientException e) {
                lastError = e;
            }

            logger.warn("Image fetch failed. url={}, attempt={}/{}, reason={}", imageUrl, attempt, FETCH_ATTEMPTS,
                    lastError.getMessage());
            sleepBeforeRetry(attempt);
        }

        throw new ImageProxyException(HttpStatus.BAD_GATEWAY, "Failed to fetch image", lastError);
    }

    private void sleepBeforeRetry(int attempt) {
        if (attempt >= FETCH_ATTEMPTS) {
            return;
        }
        try {
            Thread.sleep(RETRY_BACKOFF_MILLIS * attempt);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * 원본을 목표 크기의 2배 근처까지만 축소해서 디코딩한다.
     * 9MB 원본 JPEG를 그대로 디코딩하면 이미지 하나에 수십~수백 MB의 힙을 써서
     * 동시 요청이 몰릴 때 다른 요청까지 실패할 수 있다.
     */
    static BufferedImage readDownsampled(byte[] bytes, int targetWidth) throws IOException {
        try (ImageInputStream input = ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
            if (input == null) {
                return null;
            }
            Iterator<ImageReader> readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) {
                return null;
            }

            ImageReader reader = readers.next();
            try {
                reader.setInput(input, true, true);
                int sourceWidth = reader.getWidth(0);
                ImageReadParam param = reader.getDefaultReadParam();
                int subsampling = Math.max(1, sourceWidth / (targetWidth * 2));
                param.setSourceSubsampling(subsampling, subsampling, 0, 0);
                return reader.read(0, param);
            } finally {
                reader.dispose();
            }
        }
    }

    private ProxiedImage resizeIfPossible(byte[] sourceBytes, int targetWidth, MediaType contentType) {
        if (targetWidth <= 0) {
            return new ProxiedImage(sourceBytes, resolveContentType(contentType));
        }

        try {
            BufferedImage source = readDownsampled(sourceBytes, targetWidth);
            if (source == null || source.getWidth() <= targetWidth) {
                return new ProxiedImage(sourceBytes, resolveContentType(contentType));
            }

            int targetHeight = Math.max(1, Math.round(source.getHeight() * (targetWidth / (float) source.getWidth())));
            BufferedImage resized = new BufferedImage(targetWidth, targetHeight, BufferedImage.TYPE_INT_RGB);
            Graphics2D graphics = resized.createGraphics();
            // 투명 PNG가 검은 배경으로 바뀌지 않도록 흰색으로 먼저 채운다.
            graphics.setColor(Color.WHITE);
            graphics.fillRect(0, 0, targetWidth, targetHeight);
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            graphics.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            graphics.drawImage(source, 0, 0, targetWidth, targetHeight, null);
            graphics.dispose();

            ByteArrayOutputStream output = new ByteArrayOutputStream();
            ImageIO.write(resized, "jpg", output);
            return new ProxiedImage(output.toByteArray(), MediaType.IMAGE_JPEG);
        } catch (Exception e) {
            return new ProxiedImage(sourceBytes, resolveContentType(contentType));
        }
    }

    private String normalizeAndValidate(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank() || rawUrl.length() > 2000) {
            throw new ImageProxyException(HttpStatus.BAD_REQUEST, "Image URL is required");
        }

        try {
            URI uri = new URI(rawUrl.trim());
            String host = uri.getHost();
            if (host == null || !ALLOWED_HOSTS.contains(host.toLowerCase(Locale.ROOT))) {
                throw new ImageProxyException(HttpStatus.BAD_REQUEST, "Image host is not allowed");
            }

            String scheme = uri.getScheme();
            if (!"https".equalsIgnoreCase(scheme) && !"http".equalsIgnoreCase(scheme)) {
                throw new ImageProxyException(HttpStatus.BAD_REQUEST, "Image scheme is not allowed");
            }

            return new URI("https", uri.getUserInfo(), host, uri.getPort(), uri.getPath(), uri.getQuery(), null)
                    .toString();
        } catch (URISyntaxException e) {
            throw new ImageProxyException(HttpStatus.BAD_REQUEST, "Image URL is invalid", e);
        }
    }

    private String sourceUrlForProxy(String rawUrl) {
        String proxiedSourceUrl = extractProxiedSourceUrl(rawUrl);
        return proxiedSourceUrl == null ? rawUrl : proxiedSourceUrl;
    }

    private String extractProxiedSourceUrl(String rawUrl) {
        try {
            URI uri = new URI(rawUrl.trim());
            if (!"/api/image-proxy".equals(uri.getPath()) || uri.getRawQuery() == null) {
                return null;
            }

            for (String param : uri.getRawQuery().split("&")) {
                int separator = param.indexOf('=');
                if (separator <= 0) {
                    continue;
                }
                String key = URLDecoder.decode(param.substring(0, separator), StandardCharsets.UTF_8);
                if ("url".equals(key)) {
                    return URLDecoder.decode(param.substring(separator + 1), StandardCharsets.UTF_8);
                }
            }
        } catch (URISyntaxException ignored) {
            return null;
        }
        return null;
    }

    private String normalizedPublicBaseUrl() {
        String baseUrl = publicBaseUrl == null || publicBaseUrl.isBlank()
                ? "https://api.heritageload.store"
                : publicBaseUrl.trim();
        return baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
    }

    private int normalizeWidth(Integer requestedWidth) {
        if (requestedWidth == null || requestedWidth <= 0) {
            return 640;
        }
        return Math.max(MIN_WIDTH, Math.min(MAX_WIDTH, requestedWidth));
    }

    private MediaType resolveContentType(MediaType contentType) {
        if (contentType != null && contentType.getType().equals("image")) {
            return contentType;
        }
        return MediaType.IMAGE_JPEG;
    }

    private void pruneCache() {
        if (cache.size() < CACHE_MAX_ENTRIES) {
            return;
        }

        long now = Instant.now().toEpochMilli();
        cache.entrySet().removeIf(entry -> entry.getValue().expiresAtMillis <= now);

        int removeCount = cache.size() - CACHE_MAX_ENTRIES + 1;
        if (removeCount <= 0) {
            return;
        }

        Iterator<Map.Entry<String, CacheEntry>> iterator = cache.entrySet().iterator();
        while (iterator.hasNext() && removeCount-- > 0) {
            iterator.next();
            iterator.remove();
        }
    }

    public record ProxiedImage(byte[] bytes, MediaType contentType) {
    }

    private static class CacheEntry {
        private final ProxiedImage image;
        private final long expiresAtMillis;

        private CacheEntry(ProxiedImage image, long expiresAtMillis) {
            this.image = image;
            this.expiresAtMillis = expiresAtMillis;
        }
    }
}
