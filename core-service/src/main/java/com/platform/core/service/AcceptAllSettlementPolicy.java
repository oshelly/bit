package com.platform.core.service;

import com.platform.core.domain.SettlementPolicy;
import com.platform.core.domain.Transaction;
import org.springframework.stereotype.Component;

/** Default policy: settlement is simulated and always succeeds. Tests override it with a {@code @Primary} bean. */
@Component
public class AcceptAllSettlementPolicy implements SettlementPolicy {

    @Override
    public boolean accepts(Transaction transaction) {
        return true;
    }
}
