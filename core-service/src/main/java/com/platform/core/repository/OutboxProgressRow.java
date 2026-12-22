package com.platform.core.repository;

/** The two columns {@link OutboxEventRepository#lockProgress} needs to decide the next retry step. */
public record OutboxProgressRow(String status, int retryCount) {
}
