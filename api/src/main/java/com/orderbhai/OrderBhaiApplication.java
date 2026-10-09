package com.orderbhai;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class OrderBhaiApplication {
    public static void main(String[] args) {
        SpringApplication.run(OrderBhaiApplication.class, args);
    }
}
