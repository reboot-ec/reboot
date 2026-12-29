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

    @Test
    void rejectsEveryTransitionOutsideThePublishedLifecycle() {
        for (RecyclingStatus current : RecyclingStatus.values()) {
            for (RecyclingStatus target : RecyclingStatus.values()) {
                boolean valid = (current == RecyclingStatus.REQUESTED
                        && java.util.Set.of(RecyclingStatus.ACCEPTED, RecyclingStatus.REJECTED,
                        RecyclingStatus.CANCELLED).contains(target))
                        || (current == RecyclingStatus.ACCEPTED
                        && java.util.Set.of(RecyclingStatus.RECEIVED, RecyclingStatus.CANCELLED).contains(target))
                        || (current == RecyclingStatus.RECEIVED && target == RecyclingStatus.PROCESSING)
                        || (current == RecyclingStatus.PROCESSING && target == RecyclingStatus.COMPLETED);

                assertThat(RecyclingLifecycle.canTransition(current, target))
                        .as("%s -> %s", current, target).isEqualTo(valid);
            }
        }
    }
}
