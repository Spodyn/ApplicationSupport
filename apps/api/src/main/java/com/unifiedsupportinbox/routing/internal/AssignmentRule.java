package com.unifiedsupportinbox.routing.internal;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

record AssignmentRule(
        UUID id,
        int position,
        String name,
        boolean enabled,
        List<UUID> channelIds,
        List<UUID> customerIds,
        List<String> phrases,
        List<String> topics,
        TargetType targetType,
        List<UUID> targetUserIds,
        UUID lastAssignedUserId,
        Instant updatedAt,
        long version) {

    enum TargetType { USER, ROUND_ROBIN }
}
