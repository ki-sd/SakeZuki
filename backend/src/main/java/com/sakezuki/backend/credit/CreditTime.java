package com.sakezuki.backend.credit;

import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
class CreditTime {
    @Bean
    Clock creditClock() {
        return Clock.systemUTC();
    }
}
