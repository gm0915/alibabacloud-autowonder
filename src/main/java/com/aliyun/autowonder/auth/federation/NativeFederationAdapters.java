package com.aliyun.autowonder.auth.federation;

import com.aliyun.autowonder.json.JSONObject;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.io.IOException;
import java.util.Map;

/**
 * Vendor APIs are deliberately fixed; credentials cannot be redirected to an administrator-supplied
 * host.
 */
@Configuration
public class NativeFederationAdapters {
    @Bean
    FederationProtocolAdapter dingTalkFederationAdapter(FederationHttpTransport transport) {
        return new NativeAdapter(FederationProtocol.DINGTALK, transport);
    }

    @Bean
    FederationProtocolAdapter feishuFederationAdapter(FederationHttpTransport transport) {
        return new NativeAdapter(FederationProtocol.FEISHU, transport);
    }

    @Bean
    FederationProtocolAdapter wecomFederationAdapter(FederationHttpTransport transport) {
        return new NativeAdapter(FederationProtocol.WECOM, transport);
    }

    static final class NativeAdapter implements FederationProtocolAdapter {
        private final FederationProtocol type;
        private final FederationHttpTransport http;

        NativeAdapter(FederationProtocol type, FederationHttpTransport http) {
            this.type = type;
            this.http = http;
        }

        public FederationProtocol protocol() {
            return type;
        }

        public AuthorizationRedirect buildAuthorizationRedirect(
                FederationConnectionDO c, String callback, String state) {
            FederationProtocolSettings.validate(c, type);
            String url =
                    switch (type) {
                        case DINGTALK ->
                                OAuth2FederationAdapter.append(
                                        "https://login.dingtalk.com/oauth2/auth",
                                        "client_id",
                                        c.getClientId(),
                                        "redirect_uri",
                                        callback,
                                        "state",
                                        state,
                                        "response_type",
                                        "code",
                                        "scope",
                                        "openid corpid",
                                        "prompt",
                                        "consent");
                        case FEISHU ->
                                OAuth2FederationAdapter.append(
                                        "https://accounts.feishu.cn/open-apis/authen/v1/authorize",
                                        "client_id",
                                        c.getClientId(),
                                        "redirect_uri",
                                        callback,
                                        "state",
                                        state,
                                        "response_type",
                                        "code",
                                        "scope",
                                        c.getScopes());
                        case WECOM ->
                                "workbench"
                                                .equals(
                                                        FederationProtocolSettings.get(
                                                                c, "entry", "browser"))
                                        ? OAuth2FederationAdapter.append(
                                                        "https://open.weixin.qq.com/connect/oauth2/authorize",
                                                        "appid",
                                                        c.getIssuer(),
                                                        "redirect_uri",
                                                        callback,
                                                        "response_type",
                                                        "code",
                                                        "scope",
                                                        "snsapi_base",
                                                        "state",
                                                        state,
                                                        "agentid",
                                                        FederationProtocolSettings.get(
                                                                c, "agentId", null))
                                                + "#wechat_redirect"
                                        : OAuth2FederationAdapter.append(
                                                "https://open.work.weixin.qq.com/wwopen/sso/qrConnect",
                                                "appid",
                                                c.getIssuer(),
                                                "agentid",
                                                FederationProtocolSettings.get(c, "agentId", null),
                                                "redirect_uri",
                                                callback,
                                                "state",
                                                state);
                        default ->
                                throw FederationProtocolSettings.invalid(
                                        "unsupported native protocol");
                    };
            return new AuthorizationRedirect(url, Map.of("redirectUri", callback));
        }

        public ExternalIdentity verifyCallback(
                FederationConnectionDO c,
                FederationCallbackContext context,
                Map<String, String> state) {
            if (context.parameter("error") != null)
                throw FederationProtocolSettings.rejected("vendor authorization rejected");
            String code = context.parameter("code");
            if (code == null) code = context.parameter("authCode");
            code = OAuth2FederationAdapter.nonempty(code);
            try {
                return switch (type) {
                    case DINGTALK -> dingtalk(c, code, "workbench".equals(state.get("entry")));
                    case FEISHU -> feishu(c, code, context.callbackUrl());
                    case WECOM -> wecom(c, code);
                    default ->
                            throw FederationProtocolSettings.invalid("unsupported native protocol");
                };
            } catch (IOException | IllegalArgumentException e) {
                throw FederationProtocolSettings.rejected("vendor identity verification failed");
            }
        }

        private ExternalIdentity dingtalk(FederationConnectionDO c, String code, boolean workbench)
                throws IOException {
            JSONObject app =
                    jsonPost(
                            "https://api.dingtalk.com/v1.0/oauth2/accessToken",
                            Map.of("appKey", c.getClientId(), "appSecret", c.getClientSecret()));
            String appToken = required(app, "accessToken");
            String userId;
            if (workbench) {
                JSONObject user =
                        jsonPost(
                                OAuth2FederationAdapter.append(
                                        "https://oapi.dingtalk.com/topapi/v2/user/getuserinfo",
                                        "access_token",
                                        appToken),
                                Map.of("code", code));
                requireSuccess(user, "errcode");
                userId = required(object(user, "result"), "userid");
            } else {
                JSONObject token =
                        jsonPost(
                                "https://api.dingtalk.com/v1.0/oauth2/userAccessToken",
                                Map.of(
                                        "clientId",
                                        c.getClientId(),
                                        "clientSecret",
                                        c.getClientSecret(),
                                        "code",
                                        code,
                                        "grantType",
                                        "authorization_code"));
                if (!c.getIssuer().equals(required(token, "corpId")))
                    throw FederationProtocolSettings.rejected("DingTalk corpId mismatch");
                JSONObject user =
                        OAuth2FederationAdapter.document(
                                http.get(
                                        "https://api.dingtalk.com/v1.0/contact/users/me",
                                        Map.of(
                                                "x-acs-dingtalk-access-token",
                                                required(token, "accessToken"))));
                JSONObject converted =
                        jsonPost(
                                OAuth2FederationAdapter.append(
                                        "https://oapi.dingtalk.com/topapi/user/getbyunionid",
                                        "access_token",
                                        appToken),
                                Map.of("unionid", required(user, "unionId")));
                requireSuccess(converted, "errcode");
                userId = required(object(converted, "result"), "userid");
            }
            JSONObject member =
                    jsonPost(
                            OAuth2FederationAdapter.append(
                                    "https://oapi.dingtalk.com/topapi/v2/user/get",
                                    "access_token",
                                    appToken),
                            Map.of("userid", userId));
            requireSuccess(member, "errcode");
            JSONObject profile = object(member, "result");
            if (!userId.equals(required(profile, "userid"))
                    || Boolean.FALSE.equals(profile.get("active")))
                throw FederationProtocolSettings.rejected(
                        "DingTalk internal member is unavailable");
            return new ExternalIdentity(
                    c.getId(),
                    c.getIssuer(),
                    userId,
                    profile.getString("name"),
                    profile.getString("email"),
                    null,
                    userId);
        }

        private ExternalIdentity feishu(FederationConnectionDO c, String code, String callback)
                throws IOException {
            JSONObject token =
                    jsonPost(
                            "https://open.feishu.cn/open-apis/authen/v2/oauth/token",
                            Map.of(
                                    "grant_type",
                                    "authorization_code",
                                    "client_id",
                                    c.getClientId(),
                                    "client_secret",
                                    c.getClientSecret(),
                                    "code",
                                    code,
                                    "redirect_uri",
                                    callback));
            requireSuccess(token, "code");
            JSONObject response =
                    OAuth2FederationAdapter.document(
                            http.get(
                                    "https://open.feishu.cn/open-apis/authen/v1/user_info",
                                    Map.of(
                                            "Authorization",
                                            "Bearer " + required(token, "access_token"))));
            requireSuccess(response, "code");
            JSONObject user = object(response, "data");
            if (!c.getIssuer().equals(required(user, "tenant_key")))
                throw FederationProtocolSettings.rejected("Feishu tenant mismatch");
            String claim = c.getSubjectClaim() == null ? "user_id" : c.getSubjectClaim();
            String subject = required(user, claim);
            String issuer = c.getIssuer();
            if ("open_id".equals(claim)) issuer = issuer + ":app:" + c.getClientId();
            return new ExternalIdentity(
                    c.getId(),
                    issuer,
                    subject,
                    user.getString("name"),
                    user.getString("email"),
                    user.getString("user_id"),
                    subject);
        }

        private ExternalIdentity wecom(FederationConnectionDO c, String code) throws IOException {
            JSONObject token =
                    OAuth2FederationAdapter.document(
                            http.get(
                                    OAuth2FederationAdapter.append(
                                            "https://qyapi.weixin.qq.com/cgi-bin/gettoken",
                                            "corpid",
                                            c.getIssuer(),
                                            "corpsecret",
                                            c.getClientSecret()),
                                    Map.of()));
            requireSuccess(token, "errcode");
            String access = required(token, "access_token");
            JSONObject identity =
                    OAuth2FederationAdapter.document(
                            http.get(
                                    OAuth2FederationAdapter.append(
                                            "https://qyapi.weixin.qq.com/cgi-bin/auth/getuserinfo",
                                            "access_token",
                                            access,
                                            "code",
                                            code),
                                    Map.of()));
            requireSuccess(identity, "errcode");
            String userId = required(identity, "userid");
            JSONObject user =
                    OAuth2FederationAdapter.document(
                            http.get(
                                    OAuth2FederationAdapter.append(
                                            "https://qyapi.weixin.qq.com/cgi-bin/user/get",
                                            "access_token",
                                            access,
                                            "userid",
                                            userId),
                                    Map.of()));
            requireSuccess(user, "errcode");
            if (!userId.equals(required(user, "userid"))
                    || !Integer.valueOf(1).equals(user.getInteger("status")))
                throw FederationProtocolSettings.rejected(
                        "WeCom member is disabled or outside the application scope");
            return new ExternalIdentity(
                    c.getId(),
                    c.getIssuer(),
                    userId,
                    user.getString("name"),
                    user.getString("email"),
                    null,
                    userId);
        }

        private JSONObject jsonPost(String url, Map<String, ?> body) throws IOException {
            return OAuth2FederationAdapter.document(
                    http.postJson(url, body, Map.of("Accept", "application/json")));
        }

        private static JSONObject object(JSONObject value, String key) {
            Object object = value.get(key);
            if (object instanceof JSONObject json) return json;
            throw FederationProtocolSettings.rejected("vendor response is incomplete");
        }

        private static String required(JSONObject value, String key) {
            return OAuth2FederationAdapter.nonempty(OAuth2FederationAdapter.text(value, key));
        }

        private static void requireSuccess(JSONObject value, String key) {
            if (!Integer.valueOf(0).equals(value.getInteger(key)))
                throw FederationProtocolSettings.rejected("vendor identity request rejected");
        }
    }
}
