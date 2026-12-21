package com.platform.core.service;

import com.platform.core.domain.IssuedToken;
import com.platform.core.domain.User;
import com.platform.core.domain.Wallet;

public record RegistrationResult(User user, Wallet wallet, IssuedToken token) {
}
