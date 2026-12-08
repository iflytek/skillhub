package com.iflytek.skillhub.dto;

import com.iflytek.skillhub.dto.LdapRegistrationResponse.Status;

public record LdapRegistrationListItem(String id, String membershipId, String displayName, Status status) {}
