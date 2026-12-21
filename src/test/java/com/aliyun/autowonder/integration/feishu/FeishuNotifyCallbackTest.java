package com.aliyun.autowonder.integration.feishu;

import com.aliyun.autowonder.im.ImGroupChatCredentials;
import com.aliyun.autowonder.im.PlatformImChannelConfigDO;
import com.aliyun.autowonder.im.PlatformImChannelConfigService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The notification application callback authenticates its own route and never enters business. */
class FeishuNotifyCallbackTest {

    private final ObjectMapper json = new ObjectMapper();
    private final PlatformImChannelConfigService imConfigs =
            mock(PlatformImChannelConfigService.class);
    private final FeishuInbox inbox = mock(FeishuInbox.class);
    private final FeishuBindingService bindings = mock(FeishuBindingService.class);
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new FeishuCallbackController(
            mock(FeishuBindingDao.class), bindings, inbox, json, imConfigs, null, null)).build();

    @Test
    void unknownOrNonNotificationConfigsAreRejected() throws Exception {
        when(imConfigs.findChannelConfigById(50L)).thenReturn(config("FEISHU", "GROUP_CHAT"));
        when(imConfigs.findChannelConfigById(51L)).thenReturn(config("DINGTALK", "NOTIFY"));
        when(imConfigs.findChannelConfigById(52L)).thenReturn(config("FEISHU", "NOTIFY"));
        when(imConfigs.decryptNotifyCredentials(config("FEISHU", "NOTIFY"))).thenReturn(null);

        mvc.perform(post("/api/integrations/feishu/notify-callback?configId=49")
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/integrations/feishu/notify-callback?configId=50")
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/integrations/feishu/notify-callback?configId=51")
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/integrations/feishu/notify-callback?configId=52")
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isNotFound());
        verifyNoInteractions(inbox);
    }

    @Test
    void notificationCallbackVerifiesChallengeAndApplicationIdentity() throws Exception {
        PlatformImChannelConfigDO config = config("FEISHU", "NOTIFY");
        config.setAppKey("cli_notify");
        when(imConfigs.findChannelConfigById(60L)).thenReturn(config);
        when(imConfigs.decryptNotifyCredentials(config))
                .thenReturn(new ImGroupChatCredentials("notify-secret", "vt", null));
        String url = "/api/integrations/feishu/notify-callback?configId=60";

        mvc.perform(post(url).contentType(MediaType.APPLICATION_JSON).content("not-json"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post(url).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"type\":\"url_verification\",\"token\":\"vt\",\"challenge\":\"hi\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.challenge").value("hi"));
        mvc.perform(post(url).contentType(MediaType.APPLICATION_JSON)
                        .content(headerEvent("cli_other", "im.message.receive_v1")))
                .andExpect(status().isForbidden());
        mvc.perform(post(url).contentType(MediaType.APPLICATION_JSON)
                        .content(headerEvent("cli_notify", "im.message.receive_v1")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(0));
        mvc.perform(post(url).contentType(MediaType.APPLICATION_JSON)
                        .content(headerEvent("cli_notify", "im.chat.member.bot.added_v1")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(0));

        verifyNoInteractions(inbox);
    }

    @Test
    void notificationCallbackRejectsUnreadableCredentialsAndBlankChallenges() throws Exception {
        PlatformImChannelConfigDO config = config("FEISHU", "NOTIFY");
        config.setAppKey("cli_notify");
        when(imConfigs.findChannelConfigById(61L)).thenReturn(config);
        when(imConfigs.decryptNotifyCredentials(config))
                .thenThrow(new IllegalStateException("kms down"));
        mvc.perform(post("/api/integrations/feishu/notify-callback?configId=61")
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isNotFound());

        doReturn(new ImGroupChatCredentials("notify-secret", "vt", null))
                .when(imConfigs).decryptNotifyCredentials(config);
        mvc.perform(post("/api/integrations/feishu/notify-callback?configId=61")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"type\":\"url_verification\",\"token\":\"vt\",\"challenge\":\" \"}"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(inbox);
    }

    @Test
    void notificationCallbackRejectsMissingSecretsAndRequiresTheConfigService() throws Exception {
        PlatformImChannelConfigDO config = config("FEISHU", "NOTIFY");
        when(imConfigs.findChannelConfigById(62L)).thenReturn(config);
        when(imConfigs.decryptNotifyCredentials(config))
                .thenReturn(new ImGroupChatCredentials(null, null, null));
        mvc.perform(post("/api/integrations/feishu/notify-callback?configId=62")
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isNotFound());

        doReturn(new ImGroupChatCredentials(" ", null, null))
                .when(imConfigs).decryptNotifyCredentials(config);
        mvc.perform(post("/api/integrations/feishu/notify-callback?configId=62")
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isNotFound());

        MockMvc legacy = MockMvcBuilders.standaloneSetup(new FeishuCallbackController(
                mock(FeishuBindingDao.class), bindings, inbox, json)).build();
        legacy.perform(post("/api/integrations/feishu/notify-callback?configId=62")
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isNotFound());
        verifyNoInteractions(inbox);
    }

    private static PlatformImChannelConfigDO config(String provider, String purpose) {
        PlatformImChannelConfigDO row = new PlatformImChannelConfigDO();
        row.setId(50L);
        row.setProvider(provider);
        row.setPurpose(purpose);
        row.setAppKey("cli_notify");
        row.setEnabled(1);
        row.setSubscriptionMode("HTTP");
        row.setCredentialRef("kms://notify");
        return row;
    }

    private static String headerEvent(String appId, String eventType) {
        return "{\"header\":{\"token\":\"vt\",\"app_id\":\"" + appId + "\",\"event_type\":\""
                + eventType + "\"},\"event\":{\"message\":{\"chat_type\":\"group\"}}}";
    }
}