package com.system.hms.rent;

import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.ZoneId;

@Component
public class RentRecordScheduler {
    private final RentRecordService rentRecordService;

    public RentRecordScheduler(RentRecordService rentRecordService) {
        this.rentRecordService = rentRecordService;
    }

    @Scheduled(cron = "0 5 0 * * *", zone = "Asia/Kolkata")
    public void generateRentRecordsAtCycleBoundaries() {
        rentRecordService.generateForActiveResidents(LocalDate.now(ZoneId.of("Asia/Kolkata")));
    }

    /**
     * Catch up on boot.
     *
     * <p>The daily run only fires if the process is awake at 00:05 IST, and a
     * sleeping instance (free hosting spins down when idle) simply misses it -
     * the cron does not replay. Generation is idempotent and loops over every
     * missed cycle, so running it at startup is always safe and makes a late
     * boot the same as an on-time run.
     */
    @EventListener(ApplicationReadyEvent.class)
    public void catchUpOnStartup() {
        rentRecordService.generateForActiveResidents(LocalDate.now(ZoneId.of("Asia/Kolkata")));
    }
}