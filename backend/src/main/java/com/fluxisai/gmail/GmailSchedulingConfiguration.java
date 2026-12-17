package com.fluxisai.gmail;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Enables the daily retention purge (D6). No other Gmail work is scheduled. */
@Configuration
@EnableScheduling
public class GmailSchedulingConfiguration {
}
