package com.studymate.member;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {
		"spring.datasource.url=jdbc:h2:mem:studymate-context-test",
		"spring.datasource.driver-class-name=org.h2.Driver",
		"spring.datasource.username=sa",
		"spring.datasource.password=",
		"spring.jpa.hibernate.ddl-auto=create-drop",
		"jwt.secret=studymate-test-only-secret-01234567890123456789",
		"jwt.access-token-expiration-seconds=3600"
})
class StudymateApplicationTests {

	@Test
	void contextLoads() {
	}
}
