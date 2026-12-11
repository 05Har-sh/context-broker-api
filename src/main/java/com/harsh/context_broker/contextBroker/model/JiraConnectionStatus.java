package com.harsh.context_broker.contextBroker.model;

public enum JiraConnectionStatus {
    CONNECTED,
    CONFIGURATION_REQUIRED,
    WEBHOOK_SETUP_PENDING,
    WEBHOOK_SETUP_FAILED,
    REAUTH_REQUIRED,
    DISCONNECTED
}
