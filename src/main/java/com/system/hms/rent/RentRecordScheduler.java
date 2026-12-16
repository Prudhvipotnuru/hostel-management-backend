package com.system.hms.rent;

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
}