package com.platform.identity.service;

import com.platform.identity.domain.IssuedToken;
import com.platform.identity.domain.User;

public record LoginResult(User user, IssuedToken token) {
}
