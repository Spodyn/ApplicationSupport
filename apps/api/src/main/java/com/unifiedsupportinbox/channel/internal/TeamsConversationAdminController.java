package com.unifiedsupportinbox.channel.internal;

import com.unifiedsupportinbox.channel.TeamsConversationConfiguration.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.util.*;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/admin")
class TeamsConversationAdminController {
    private final TeamsConversationConfigurationService settings;
    TeamsConversationAdminController(TeamsConversationConfigurationService settings){this.settings=settings;}
    @GetMapping("/teams-conversation-settings")
    List<TeamsConversationConfigurationService.Setting> list(Authentication actor){return settings.list(actor);}
    @PutMapping("/integrations/{integrationId}/teams-conversation-mode")
    TeamsConversationConfigurationService.Setting integration(@PathVariable UUID integrationId,@Valid @RequestBody DefaultInput input,Authentication actor){
        return settings.setDefault(actor,integrationId,input.mode(),input.revision());
    }
    @PutMapping("/channels/{channelId}/teams-conversation-mode")
    TeamsConversationConfigurationService.Setting channel(@PathVariable UUID channelId,@Valid @RequestBody ChannelModeRequest input,Authentication actor){
        return settings.setChannel(actor,channelId,input.selection(),input.revision());
    }
    record DefaultInput(@NotNull Mode mode,@NotNull @Min(0) Long revision) {}
    record ChannelModeRequest(@NotNull Selection selection,@NotNull @Min(0) Long revision) {}
}
