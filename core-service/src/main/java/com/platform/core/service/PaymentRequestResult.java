package com.platform.core.service;

import com.platform.core.domain.PaymentRequest;

public record PaymentRequestResult(PaymentRequest request, boolean replayed) {
}
