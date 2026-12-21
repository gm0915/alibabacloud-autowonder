package com.aliyun.autowonder.websocket;

import com.aliyun.autowonder.access.WorkspaceAccessLevel;
import com.aliyun.autowonder.workspace.WorkspaceMemberDao;
import org.springframework.stereotype.Service;

@Service
public class RuntimeRealtimeAuthorizationService implements RealtimeChannelAuthorizationService {
    private final WorkspaceMemberDao members;
    public RuntimeRealtimeAuthorizationService(WorkspaceMemberDao members) { this.members=members; }
    public boolean supports(String channel) { return channel!=null && channel.startsWith("runtimes:"); }
    public boolean authorize(long workspaceId,long userId,String channel) {
        if(workspaceId<=0 || userId<=0 || !("runtimes:"+workspaceId).equals(channel)) return false;
        var member=members.findByWorkspaceAndUser(workspaceId,userId);
        if(member==null || !Integer.valueOf(1).equals(member.getStatus())) return false;
        try { return WorkspaceAccessLevel.valueOf(member.getAccessLevel()).allows(WorkspaceAccessLevel.READ_ONLY); }
        catch(RuntimeException invalid) { return false; }
    }
}
