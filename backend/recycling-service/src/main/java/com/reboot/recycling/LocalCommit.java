package com.reboot.recycling;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.function.Supplier;

@Component
class LocalCommit {
    @Transactional
    public <T> T run(Supplier<T> writes) {
        return writes.get();
    }
}
