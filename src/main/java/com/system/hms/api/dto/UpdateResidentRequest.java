package com.system.hms.api.dto;

import jakarta.validation.constraints.Email;

/** Request body for UpdateResidentRequest. */
public record UpdateResidentRequest(String fullName, String phoneNumber,
                                        @jakarta.validation.constraints.Email String email) {
}
