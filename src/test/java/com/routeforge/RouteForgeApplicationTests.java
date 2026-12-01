package com.routeforge;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:routeforge-startup")
class RouteForgeApplicationTests {

    @Test
    void contextLoads() {
    }

}
