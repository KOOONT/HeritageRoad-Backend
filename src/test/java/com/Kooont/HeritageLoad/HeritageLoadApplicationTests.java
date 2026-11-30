package com.Kooont.HeritageLoad;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {
		"data-key=test-data-key",
		"kakao-api-key=test-kakao-key"
})
class HeritageLoadApplicationTests {

	@Test
	void contextLoads() {
	}

}
