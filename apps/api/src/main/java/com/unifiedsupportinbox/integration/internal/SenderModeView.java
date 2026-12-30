package com.unifiedsupportinbox.integration.internal;

import com.unifiedsupportinbox.integration.IntegrationProvider;

record SenderModeView(IntegrationProvider provider, String mode, long version, boolean supportAccountReady,
        String plannedMode, String accountName) {
}
