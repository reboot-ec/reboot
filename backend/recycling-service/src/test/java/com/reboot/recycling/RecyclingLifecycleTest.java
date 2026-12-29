package com.reboot.recycling;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class RecyclingLifecycleTest {

    @Test
    void allowsTheCompleteProviderLifecycle() {
        assertThat(RecyclingLifecycle.canTransition(RecyclingStatus.REQUESTED, RecyclingStatus.ACCEPTED)).isTrue();
        assertThat(RecyclingLifecycle.canTransition(RecyclingStatus.REQUESTED, RecyclingStatus.REJECTED)).isTrue();
        assertThat(RecyclingLifecycle.canTransition(RecyclingStatus.ACCEPTED, RecyclingStatus.RECEIVED)).isTrue();
        assertThat(RecyclingLifecycle.canTransition(RecyclingStatus.RECEIVED, RecyclingStatus.PROCESSING)).isTrue();
        assertThat(RecyclingLifecycle.canTransition(RecyclingStatus.PROCESSING, RecyclingStatus.COMPLETED)).isTrue();
    }

    @Test
    void allowsCancellationBeforePhysicalReception() {
        assertThat(RecyclingLifecycle.canTransition(RecyclingStatus.REQUESTED, RecyclingStatus.CANCELLED)).isTrue();
        assertThat(RecyclingLifecycle.canTransition(RecyclingStatus.ACCEPTED, RecyclingStatus.CANCELLED)).isTrue();
        assertThat(RecyclingLifecycle.canTransition(RecyclingStatus.RECEIVED, RecyclingStatus.CANCELLED)).isFalse();
        assertThat(RecyclingLifecycle.canTransition(RecyclingStatus.PROCESSING, RecyclingStatus.CANCELLED)).isFalse();
        assertThat(RecyclingLifecycle.canTransition(RecyclingStatus.COMPLETED, RecyclingStatus.CANCELLED)).isFalse();
    }
}
