package dev.venkat.ledgerforge;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class LedgerForgeApplication {
    public static void main(String[] args) {
        SpringApplication.run(LedgerForgeApplication.class, args);
    }
}
