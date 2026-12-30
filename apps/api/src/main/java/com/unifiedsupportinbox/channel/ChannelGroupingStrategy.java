package com.unifiedsupportinbox.channel;

public enum ChannelGroupingStrategy {
    SLACK_ROOT_THREAD,
    TEAMS_ROOT_REPLIES,
    TELEGRAM_TOPIC,
    TELEGRAM_CHAT_ACTIVE_CASE,
    EMAIL_THREAD,
    WHATSAPP_CONTACT,
    DISCORD_ROOT_THREAD,
    TEAMS_PERSONAL_CHAT
}
