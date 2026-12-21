package com.aliyun.autowonder.im;

import com.aliyun.autowonder.access.SystemAdminService;
import com.aliyun.autowonder.common.result.Result;
import com.aliyun.autowonder.context.AutoWonderContext;
import com.aliyun.autowonder.im.dto.GroupChatConfigVO;
import com.aliyun.autowonder.im.dto.ImBotConfigVO;
import com.aliyun.autowonder.im.dto.ImChannelConfigVO;
import com.aliyun.autowonder.im.dto.ImChannelImpactVO;
import com.aliyun.autowonder.im.dto.PlatformImChannelConfigVO;
import com.aliyun.autowonder.im.dto.PlatformImSelectionVO;
import com.aliyun.autowonder.im.dto.SelectImChannelRequest;
import com.aliyun.autowonder.im.dto.UpdateDingTalkChannelRequest;
import com.aliyun.autowonder.im.dto.UpdateGroupChatConfigRequest;
import com.aliyun.autowonder.im.dto.UpdateImChannelConfigRequest;
import com.aliyun.autowonder.integration.feishu.FeishuLongConnectionStatusStore;
import com.aliyun.autowonder.integration.wecom.WecomConnectionStatusStore;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import javax.validation.Valid;
import java.util.List;

@RestController
@RequestMapping("/api/platform/im-channels")
public class PlatformImChannelConfigController {
    private final PlatformImChannelConfigService configService;
    private final SystemAdminService systemAdminService;
    private final ImChannelRuntimeStatusService statusService;
    private final FeishuLongConnectionStatusStore connectionStatusStore;
    private final WecomConnectionStatusStore wecomStatusStore;

    public PlatformImChannelConfigController(
            PlatformImChannelConfigService configService,
            SystemAdminService systemAdminService) {
        this(configService, systemAdminService, null, null, null);
    }

    public PlatformImChannelConfigController(
            PlatformImChannelConfigService configService,
            SystemAdminService systemAdminService,
            ImChannelRuntimeStatusService statusService) {
        this(configService, systemAdminService, statusService, null, null);
    }

    public PlatformImChannelConfigController(
            PlatformImChannelConfigService configService,
            SystemAdminService systemAdminService,
            ImChannelRuntimeStatusService statusService,
            FeishuLongConnectionStatusStore connectionStatusStore) {
        this(configService, systemAdminService, statusService, connectionStatusStore, null);
    }

    @Autowired
    public PlatformImChannelConfigController(
            PlatformImChannelConfigService configService,
            SystemAdminService systemAdminService,
            ImChannelRuntimeStatusService statusService,
            FeishuLongConnectionStatusStore connectionStatusStore,
            WecomConnectionStatusStore wecomStatusStore) {
        this.configService = configService;
        this.systemAdminService = systemAdminService;
        this.statusService = statusService;
        this.connectionStatusStore = connectionStatusStore;
        this.wecomStatusStore = wecomStatusStore;
    }

    @GetMapping
    public Result<List<PlatformImChannelConfigVO>> list() {
        List<PlatformImChannelConfigVO> channels =
                configService.list(AutoWonderContext.get().getUserId());
        channels.forEach(this::withWecomStatus);
        return Result.ok(channels);
    }

    @GetMapping("/wecom")
    public Result<PlatformImChannelConfigVO> wecom() {
        systemAdminService.requireSystemAdmin(AutoWonderContext.get().getUserId(),
                "配置企业微信机器人", "access.admin.im_denied");
        PlatformImChannelConfigVO vo = configService.list(AutoWonderContext.get().getUserId())
                .stream().filter(item -> "WECOM".equals(item.getProvider())).findFirst()
                .orElseGet(() -> {
                    PlatformImChannelConfigVO empty = new PlatformImChannelConfigVO();
                    empty.setProvider("WECOM");
                    empty.setPurpose(ImChannelPurpose.NOTIFY.name());
                    empty.setSelected(true);
                    return empty;
                });
        return Result.ok(withWecomStatus(vo));
    }

    @PutMapping("/wecom")
    public Result<PlatformImChannelConfigVO> updateWecom(
            @Valid @RequestBody UpdateDingTalkChannelRequest request) {
        systemAdminService.requireSystemAdmin(AutoWonderContext.get().getUserId(),
                "配置企业微信机器人", "access.admin.im_denied");
        return Result.ok(withWecomStatus(
                configService.updateWecom(AutoWonderContext.get().getUserId(), request)));
    }

    @PutMapping("/feishu")
    public Result<PlatformImChannelConfigVO> updateFeishu(
            @Valid @RequestBody UpdateDingTalkChannelRequest request) {
        systemAdminService.requireSystemAdmin(AutoWonderContext.get().getUserId(), "配置协作通知", "access.admin.im_denied");
        return Result.ok(configService.update(AutoWonderContext.get().getUserId(), "FEISHU", request));
    }

    @PutMapping("/dingtalk")
    public Result<PlatformImChannelConfigVO> updateDingTalk(
            @Valid @RequestBody UpdateDingTalkChannelRequest request) {
        systemAdminService.requireSystemAdmin(AutoWonderContext.get().getUserId(), "配置协作通知", "access.admin.im_denied");
        return Result.ok(configService.updateDingTalk(
                AutoWonderContext.get().getUserId(), request));
    }

    @GetMapping("/selection")
    public Result<PlatformImSelectionVO> selection() {
        return Result.ok(configService.selection());
    }

    @PutMapping("/selection")
    public Result<PlatformImSelectionVO> selectProvider(
            @Valid @RequestBody SelectImChannelRequest request) {
        systemAdminService.requireSystemAdmin(AutoWonderContext.get().getUserId(), "配置协作渠道", "access.admin.im_selection_denied");
        return Result.ok(configService.selectProvider(AutoWonderContext.get().getUserId(),
                request.getProvider(), request.getExpectedGeneration()));
    }

    @GetMapping("/{provider}/group-chat")
    public Result<GroupChatConfigVO> groupChat(@PathVariable String provider) {
        systemAdminService.requireSystemAdmin(AutoWonderContext.get().getUserId(), "配置共享群聊机器人", "access.admin.im_group_chat_denied");
        return Result.ok(withStatus(configService.groupChat(provider)));
    }

    @PutMapping("/{provider}/group-chat")
    public Result<GroupChatConfigVO> updateGroupChat(@PathVariable String provider,
                                                     @Valid @RequestBody UpdateGroupChatConfigRequest request) {
        systemAdminService.requireSystemAdmin(AutoWonderContext.get().getUserId(), "配置共享群聊机器人", "access.admin.im_group_chat_denied");
        return Result.ok(withStatus(configService.updateGroupChat(
                AutoWonderContext.get().getUserId(), provider, request)));
    }

    @GetMapping("/{provider}/configuration")
    public Result<ImChannelConfigVO> configuration(@PathVariable String provider) {
        systemAdminService.requireSystemAdmin(AutoWonderContext.get().getUserId(),
                "配置消息渠道机器人", "access.admin.im_denied");
        return Result.ok(withConfigurationStatus(configService.configuration(provider)));
    }

    @PostMapping("/{provider}/configuration/impact")
    public Result<ImChannelImpactVO> previewImpact(@PathVariable String provider,
                                                   @Valid @RequestBody UpdateImChannelConfigRequest request) {
        systemAdminService.requireSystemAdmin(AutoWonderContext.get().getUserId(),
                "配置消息渠道机器人", "access.admin.im_denied");
        return Result.ok(configService.previewImpact(
                AutoWonderContext.get().getUserId(), provider, request));
    }

    @PutMapping("/{provider}/configuration")
    public Result<ImChannelConfigVO> updateConfiguration(@PathVariable String provider,
                                                         @Valid @RequestBody UpdateImChannelConfigRequest request) {
        systemAdminService.requireSystemAdmin(AutoWonderContext.get().getUserId(),
                "配置消息渠道机器人", "access.admin.im_denied");
        return Result.ok(withConfigurationStatus(configService.updateConfiguration(
                AutoWonderContext.get().getUserId(), provider, request)));
    }

    private ImChannelConfigVO withConfigurationStatus(ImChannelConfigVO vo) {
        if (vo == null) {
            return null;
        }
        if ("WECOM".equals(vo.getProvider())) {
            ImBotConfigVO bot = vo.getUnified() != null ? vo.getUnified() : vo.getNotify();
            if (PlatformImChannelConfigService.SUBSCRIPTION_MODE_HTTP.equals(vo.getSubscriptionMode())) {
                if (bot != null) {
                    bot.setConnectionStatus("NOT_APPLICABLE");
                }
            } else {
                fillWecomStatus(bot);
            }
            return vo;
        }
        if (!"FEISHU".equals(vo.getProvider())
                || !PlatformImChannelConfigService.SUBSCRIPTION_MODE_LONG_CONNECTION
                        .equals(vo.getSubscriptionMode())
                || connectionStatusStore == null) {
            return vo;
        }
        fillConnectionStatus(vo.getNotify());
        fillConnectionStatus(vo.getGroup());
        fillConnectionStatus(vo.getUnified());
        // One effective identity shares one connection, so both purpose tags show its state.
        if (vo.getNotify() != null && vo.getGroup() != null
                && vo.getNotify().getAppKey() != null
                && vo.getNotify().getAppKey().equals(vo.getGroup().getAppKey())) {
            vo.getNotify().setConnectionStatus(vo.getGroup().getConnectionStatus());
        }
        return vo;
    }

    private void fillWecomStatus(ImBotConfigVO bot) {
        if (bot == null) {
            return;
        }
        if (bot.getConfigId() == null) {
            bot.setConnectionStatus("NOT_CONFIGURED");
            return;
        }
        if (!bot.isEnabled()) {
            bot.setConnectionStatus("DISABLED");
            return;
        }
        if (wecomStatusStore == null) {
            bot.setConnectionStatus("UNKNOWN");
            return;
        }
        try {
            PlatformImChannelConfigDO config = configService.findNotify("WECOM");
            bot.setConnectionStatus(config == null
                    ? "NOT_CONNECTED" : wecomStatusStore.get(config.getId()).name());
        } catch (RuntimeException e) {
            bot.setConnectionStatus("UNKNOWN");
        }
    }

    private void fillConnectionStatus(ImBotConfigVO bot) {
        if (bot == null) {
            return;
        }
        if (bot.getConfigId() == null) {
            bot.setConnectionStatus("NOT_CONFIGURED");
            return;
        }
        if (!bot.isEnabled()) {
            bot.setConnectionStatus("DISABLED");
            return;
        }
        try {
            bot.setConnectionStatus(connectionStatusStore.get(bot.getConfigId()).name());
        } catch (RuntimeException e) {
            bot.setConnectionStatus("UNKNOWN");
        }
    }

    private PlatformImChannelConfigVO withWecomStatus(PlatformImChannelConfigVO vo) {
        if (PlatformImChannelConfigService.SUBSCRIPTION_MODE_HTTP.equals(vo.getSubscriptionMode())) {
            vo.setConnectionStatus("NOT_APPLICABLE");
            return vo;
        }
        if (!"WECOM".equals(vo.getProvider())) {
            if (vo.getConnectionStatus() == null) {
                vo.setConnectionStatus("NOT_APPLICABLE");
            }
            return vo;
        }
        if (vo.getAppKey() == null || vo.getAppKey().isBlank()) {
            vo.setConnectionStatus("NOT_CONFIGURED");
            return vo;
        }
        if (!vo.isEnabled()) {
            vo.setConnectionStatus("DISABLED");
            return vo;
        }
        if (wecomStatusStore == null) {
            vo.setConnectionStatus("UNKNOWN");
            return vo;
        }
        try {
            PlatformImChannelConfigDO config = configService.findNotify("WECOM");
            vo.setConnectionStatus(config == null
                    ? WecomConnectionStatusStore.Status.NOT_CONNECTED.name()
                    : wecomStatusStore.get(config.getId()).name());
        } catch (RuntimeException e) {
            vo.setConnectionStatus("UNKNOWN");
        }
        return vo;
    }

    private GroupChatConfigVO withStatus(GroupChatConfigVO vo) {
        if (statusService == null) {
            vo.setStatus(ImChannelRuntimeStatusService.Status.DISABLED.name());
        } else {
            ImChannelRuntimeStatusService.RuntimeStatus status =
                    statusService.status(vo.getProvider());
            vo.setStatus(status.status().name());
            vo.setDrainingCount(status.drainingCount());
            vo.setFailedCount(status.failedCount());
            vo.setUnknownCount(status.unknownCount());
        }
        vo.setConnectionStatus(connectionStatus(vo));
        return vo;
    }

    /** The persistent-connection state is independent of the platform access status. */
    private String connectionStatus(GroupChatConfigVO vo) {
        if (!"FEISHU".equals(vo.getProvider())
                || !PlatformImChannelConfigService.SUBSCRIPTION_MODE_LONG_CONNECTION
                        .equals(vo.getSubscriptionMode())
                || connectionStatusStore == null) {
            return "NOT_APPLICABLE";
        }
        try {
            PlatformImChannelConfigDO config = configService.findGroupChat(vo.getProvider());
            return config == null
                    ? FeishuLongConnectionStatusStore.Status.NOT_CONNECTED.name()
                    : connectionStatusStore.get(config.getId()).name();
        } catch (RuntimeException e) {
            return "UNKNOWN";
        }
    }
}
