package com.platform.identity.service;

/** Result of handling a wallet-provisioned event; also the closed tag value set of the activation metric. */
public enum ActivationOutcome {
    ACTIVATED,
    ALREADY_ACTIVE,
    UNKNOWN_USER
}
