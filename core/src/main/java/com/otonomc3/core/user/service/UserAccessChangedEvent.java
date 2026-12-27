package com.otonomc3.core.user.service;

/** The user's role, password or being enabled changed: the open sessions must not go on. */
public record UserAccessChangedEvent(String username) {
}
