package com.platform.core.service;

import com.platform.core.domain.IssuedToken;
import com.platform.core.domain.User;

public record LoginResult(User user, IssuedToken token) {
}
