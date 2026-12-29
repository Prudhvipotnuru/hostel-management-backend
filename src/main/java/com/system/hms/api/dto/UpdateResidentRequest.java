package com.system.hms.api.dto;

import jakarta.validation.constraints.Email;

/** Request body for UpdateResidentRequest. */
public record UpdateResidentRequest(@jakarta.validation.constraints.Size(max = 100) String fullName,
                                    @jakarta.validation.constraints.Size(max = 20) String phoneNumber,
                                    @jakarta.validation.constraints.Email
                                    @jakarta.validation.constraints.Size(max = 254) String email) {
}
