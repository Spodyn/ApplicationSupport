package com.unifiedsupportinbox.sla.internal;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/** Cases opened before calendar changes applied to open work join the active calendar at startup. */
@Component
class OpenCaseCalendarStartup implements ApplicationRunner {
    private static final Logger LOG = LoggerFactory.getLogger(OpenCaseCalendarStartup.class);
    private final OpenCaseCalendarService calendars;

    OpenCaseCalendarStartup(OpenCaseCalendarService calendars) {
        this.calendars = calendars;
    }

    @Override
    public void run(ApplicationArguments arguments) {
        try {
            int changed = calendars.reconcile();
            if (changed > 0) LOG.info("Applied the active business calendar to {} open Cases.", changed);
        } catch (RuntimeException failure) {
            // Saving the schedule again retries this; a failed reconciliation must not stop the service.
            LOG.error("Open Cases could not be moved to the active business calendar.", failure);
        }
    }
}
