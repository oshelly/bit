package com.platform.observability;

import org.springframework.core.task.TaskDecorator;

public class MdcTaskDecorator implements TaskDecorator {

    @Override
    public Runnable decorate(Runnable runnable) {
        return LogContext.wrap(runnable);
    }
}
