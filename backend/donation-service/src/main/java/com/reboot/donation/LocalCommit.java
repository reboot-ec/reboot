package com.reboot.donation;

import java.util.function.Supplier;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
class LocalCommit {
    @Transactional
    public <T> T run(Supplier<T> writes) {
        return writes.get();
    }
}
