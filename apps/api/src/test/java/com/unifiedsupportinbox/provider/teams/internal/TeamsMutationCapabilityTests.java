package com.unifiedsupportinbox.provider.teams.internal;

import static org.assertj.core.api.Assertions.*;
import com.unifiedsupportinbox.messaging.MessageDeliveryProvider.MutationTarget;
import org.junit.jupiter.api.Test;

class TeamsMutationCapabilityTests {
    @Test void actualActivityIdsAllowCompleteInlineImageDeletionButNeverPartialFileDeletion() {
        var provider=new TeamsMessageDeliveryProvider(null,null,null,null,"bot","tenant",null,null);
        var inline=target("actual-id","[{\"contentType\":\"image/png\",\"contentUrl\":\"data:image/png;base64,c3ludGhldGlj\"}]");
        assertThat(provider.mutationCapability(inline,true,false).canDelete()).isTrue();
        assertThat(provider.mutationCapability(inline,true,false).canEdit()).isTrue();
        assertThat(provider.mutationCapability(inline,true,true).canEdit()).isTrue();
        for(String payload:java.util.List.of("[]","invalid","[{\"contentType\":\"application/vnd.microsoft.card.adaptive\"}]",
                "[{\"contentType\":\"reference\",\"contentUrl\":\"https://files.example.test/document\"}]")) {
            var caps=provider.mutationCapability(target("actual-id",payload),true,true);
            assertThat(caps.canEdit()).isTrue();assertThat(caps.canDelete()).isFalse();
        }
        var missing=provider.mutationCapability(target(null,"[]"),false,true);
        assertThat(missing.canEdit()).isFalse();assertThat(missing.canDelete()).isFalse();
        assertThat(missing.editUnavailable()).isEqualTo("PROVIDER_TARGET_UNAVAILABLE");
    }
    @Test void attachmentOnlyActivityWithRealIdentityCanGainTextWhileItsOriginalAttachmentIsPreserved() {
        var provider=new TeamsMessageDeliveryProvider(null,null,null,null,"bot","tenant",null,null);
        var target=target("actual-id","[{\"contentType\":\"application/vnd.microsoft.card.adaptive\",\"content\":{\"type\":\"AdaptiveCard\"}}]");
        var capability=provider.mutationCapability(target,true,false);
        assertThat(capability.canEdit()).isTrue();assertThat(capability.canDelete()).isFalse();
        assertThat(provider.mutationCapability(target(null,target.attachmentPayload()),true,false).canEdit()).isFalse();
    }

    @Test void sharedAccountRepliesCanOnlyBeDeletedAndOnlyWithTheGrantedPermission() {
        var graph=org.mockito.Mockito.mock(TeamsGraphReplies.class);
        var provider=new TeamsMessageDeliveryProvider(null,null,null,null,new TeamsApplications("bot","tenant"),null,null,graph);
        var account=com.unifiedsupportinbox.messaging.MessageDeliveryProvider.Sender.SUPPORT_ACCOUNT;
        var target=new MutationTarget("1700000000101","channel",null,null,null,"[]","ref");
        assertThat(provider.mutationCapability(target,true,true,account,null).deleteUnavailable()).isEqualTo("SENDER_ACCOUNT_DELETE_NOT_AUTHORIZED");
        org.mockito.Mockito.when(graph.canDelete(null,"tenant")).thenReturn(true);
        var allowed=provider.mutationCapability(target,true,true,account,null);
        assertThat(allowed.canDelete()).isTrue();assertThat(allowed.canEdit()).isFalse();
        assertThat(allowed.editUnavailable()).isEqualTo("SENDER_ACCOUNT_EDIT_UNSUPPORTED");
        assertThat(provider.mutationCapability(new MutationTarget("bad/id","channel",null,null,null,"[]","ref"),false,true,account,null).canDelete()).isFalse();
    }

    private static MutationTarget target(String id,String payload) {
        return new MutationTarget(id,"conversation","28:bot","https://smba.trafficmanager.net/emea/","standardChannel",payload,"test-only");
    }
}
