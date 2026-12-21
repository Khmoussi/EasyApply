package com.example.EasyApply.Config;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Campaign dispatcher, rate-limiter cleanup and data retention jobs. */
@Configuration
@EnableScheduling
public class SchedulingConfig {
}
