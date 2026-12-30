package com.unifiedsupportinbox;

import java.sql.Connection;
import java.sql.SQLException;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * During an update two versions run for a moment. Both answer people, but background work belongs to one of them:
 * the holder of a PostgreSQL session lock. The lock ends with the connection, so a stopped or crashed instance hands
 * over without any timeout. Off by default, because a single instance always owns the work.
 */
@Component
public class InstanceLeadership {
    static final long LOCK_KEY = 0x5553495F574F524BL; // "USI_WORK"
    private static final Logger LOG = LoggerFactory.getLogger(InstanceLeadership.class);
    private static final long CHECK_NANOS = 2_000_000_000L;

    private final DataSource dataSource;
    private final boolean coordinated;
    private Connection held;
    private long checkedAt;

    InstanceLeadership(DataSource dataSource, @Value("${usi.instance.coordinated:false}") boolean coordinated) {
        this.dataSource = dataSource;
        this.coordinated = coordinated;
    }

    /** Whether this instance may run background work now. */
    public synchronized boolean active() {
        if (!coordinated) return true;
        long now = System.nanoTime();
        if (checkedAt != 0 && now - checkedAt < CHECK_NANOS) return held != null;
        checkedAt = now;
        try {
            if (held != null && held.isValid(2)) return true;
            release();
            Connection candidate = dataSource.getConnection();
            boolean locked = false;
            try (var statement = candidate.createStatement();
                    var result = statement.executeQuery("SELECT pg_try_advisory_lock(" + LOCK_KEY + ")")) {
                locked = result.next() && result.getBoolean(1);
            } finally {
                if (!locked) candidate.close();
            }
            if (!locked) return false;
            held = candidate;
            LOG.info("This instance now runs background work.");
            return true;
        } catch (SQLException unavailable) {
            release();
            return false;
        }
    }

    private void release() {
        if (held == null) return;
        LOG.warn("This instance stopped running background work.");
        try {
            // A pooled connection would keep the session lock, so the session itself must end.
            held.abort(Runnable::run);
        } catch (SQLException ignored) {
            // The connection is already gone, and the lock with it.
        }
        held = null;
    }
}
