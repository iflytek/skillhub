package com.iflytek.skillhub.dto;

import com.iflytek.skillhub.dto.LdapRegistrationResponse.Status;

public record CasRegistrationListItem(String id, String membershipId, String displayName, String subject, Status status) {}
