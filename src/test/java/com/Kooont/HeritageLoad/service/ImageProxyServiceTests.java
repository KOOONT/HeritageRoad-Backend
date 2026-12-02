package com.Kooont.HeritageLoad.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.ExpectedCount;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class ImageProxyServiceTests {

	private static final String IMAGE_URL = "https://www.khs.go.kr/unisearch/images/treasure/2111547.jpg";

	private MockRestServiceServer server;
	private ImageProxyService service;

	@BeforeEach
	void setUp() {
		RestTemplate restTemplate = new RestTemplate();
		server = MockRestServiceServer.bindTo(restTemplate).build();
		service = new ImageProxyService(restTemplate);
	}

	@Test
	void resizesLargeImageToRequestedWidth() throws IOException {
		server.expect(requestTo(IMAGE_URL)).andRespond(withSuccess(jpeg(2400, 1600), MediaType.IMAGE_JPEG));

		ImageProxyService.ProxiedImage image = service.getImage(IMAGE_URL, 360);

		BufferedImage result = ImageIO.read(new ByteArrayInputStream(image.bytes()));
		assertThat(result.getWidth()).isEqualTo(360);
		assertThat(result.getHeight()).isEqualTo(240);
		server.verify();
	}

	@Test
	void acceptsOriginalsLargerThanOldEightMegabyteLimit() {
		// 실제 국가유산청 원본 중 9MB가 넘는 이미지가 있다. (예전에는 항상 500)
		byte[] nineMegabytes = new byte[9 * 1024 * 1024];
		server.expect(requestTo(IMAGE_URL)).andRespond(withSuccess(nineMegabytes, MediaType.IMAGE_JPEG));

		assertThat(service.getImage(IMAGE_URL, 360).bytes()).hasSize(nineMegabytes.length);
	}

	@Test
	void retriesTransientUpstreamFailures() throws IOException {
		server.expect(ExpectedCount.once(), requestTo(IMAGE_URL)).andRespond(withServerError());
		server.expect(ExpectedCount.once(), requestTo(IMAGE_URL)).andRespond(withSuccess(jpeg(400, 300), MediaType.IMAGE_JPEG));

		assertThat(service.getImage(IMAGE_URL, 360).bytes()).isNotEmpty();
		server.verify();
	}

	@Test
	void doesNotRetryClientErrors() {
		server.expect(ExpectedCount.once(), requestTo(IMAGE_URL)).andRespond(withStatus(HttpStatus.NOT_FOUND));

		assertThatThrownBy(() -> service.getImage(IMAGE_URL, 360))
				.isInstanceOfSatisfying(ImageProxyException.class,
						e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.BAD_GATEWAY));
		server.verify();
	}

	@Test
	void givesUpAfterRepeatedFailuresWithBadGateway() {
		server.expect(ExpectedCount.times(3), requestTo(IMAGE_URL)).andRespond(withServerError());

		assertThatThrownBy(() -> service.getImage(IMAGE_URL, 360))
				.isInstanceOfSatisfying(ImageProxyException.class,
						e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.BAD_GATEWAY));
		server.verify();
	}

	@Test
	void servesSecondRequestFromCache() throws IOException {
		server.expect(ExpectedCount.once(), requestTo(IMAGE_URL)).andRespond(withSuccess(jpeg(800, 600), MediaType.IMAGE_JPEG));

		service.getImage(IMAGE_URL, 360);
		service.getImage(IMAGE_URL, 360);
		server.verify();
	}

	@Test
	void rejectsDisallowedHostAsBadRequest() {
		assertThatThrownBy(() -> service.getImage("https://example.com/a.jpg", 360))
				.isInstanceOfSatisfying(ImageProxyException.class,
						e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST));
	}

	@Test
	void downsampledDecodeKeepsAtLeastTargetResolution() throws IOException {
		BufferedImage decoded = ImageProxyService.readDownsampled(jpeg(4000, 3000), 360);

		// 원본(4000px)보다 작게 디코딩하되, 목표 폭(360px) 이상은 유지해 화질을 보존한다.
		assertThat(decoded.getWidth()).isLessThan(4000).isGreaterThanOrEqualTo(360);
	}

	private static byte[] jpeg(int width, int height) throws IOException {
		BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
		ByteArrayOutputStream output = new ByteArrayOutputStream();
		ImageIO.write(image, "jpg", output);
		return output.toByteArray();
	}
}
