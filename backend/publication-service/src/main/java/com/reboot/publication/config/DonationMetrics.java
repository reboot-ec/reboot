package com.reboot.publication.config;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class DonationMetrics implements MeterBinder {
    private final JdbcTemplate jdbc;

    public DonationMetrics(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void bindTo(MeterRegistry registry) {
        registry.gauge("reboot.publication.holds.pending", jdbc, db -> db.queryForObject(
                "select count(*) from donation_holds where state='HELD'", Long.class));
        registry.gauge("reboot.publication.holds.oldest.seconds", jdbc, db -> db.queryForObject("""
                select coalesce(extract(epoch from statement_timestamp() - min(changed_at)), 0)
                from donation_holds where state='HELD'
                """, Double.class));
    }
}
