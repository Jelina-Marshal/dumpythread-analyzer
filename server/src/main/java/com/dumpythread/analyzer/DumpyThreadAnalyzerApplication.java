package com.dumpythread.analyzer;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class DumpyThreadAnalyzerApplication {
    public static void main(String[] args) {
        SpringApplication.run(DumpyThreadAnalyzerApplication.class, args);
    }
}
