package com.reboot.donation;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@org.springframework.scheduling.annotation.EnableScheduling
@SpringBootApplication
public class DonationServiceApplication {
    public static void main(String[] args) {
        SpringApplication.run(DonationServiceApplication.class, args);
    }
}
