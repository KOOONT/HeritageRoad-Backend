package com.Kooont.HeritageLoad;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ApiKeyValidatorTests {

	@Test
	void passesWhenBothKeysArePresent() {
		assertThatCode(() -> new ApiKeyValidator("data", "kakao").afterPropertiesSet())
				.doesNotThrowAnyException();
	}

	@Test
	void failsWhenDataKeyIsBlank() {
		assertThatThrownBy(() -> new ApiKeyValidator("  ", "kakao").afterPropertiesSet())
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("DATA_GO_KR_API_KEY")
				.hasMessageNotContaining("KAKAO_API_KEY");
	}

	@Test
	void reportsAllMissingKeys() {
		assertThatThrownBy(() -> new ApiKeyValidator("", null).afterPropertiesSet())
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("DATA_GO_KR_API_KEY")
				.hasMessageContaining("KAKAO_API_KEY");
	}
}
