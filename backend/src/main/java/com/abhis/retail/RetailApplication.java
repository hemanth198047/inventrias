package com.abhis.retail;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@org.springframework.scheduling.annotation.EnableScheduling
@SpringBootApplication
public class RetailApplication {
    public static void main(String[] args) { SpringApplication.run(RetailApplication.class, args); }
}
