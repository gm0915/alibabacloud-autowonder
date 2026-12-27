package com.aliyun.autowonder.email;

import com.aliyun.autowonder.branding.PlatformBrandingService;
import com.aliyun.autowonder.branding.dto.PlatformBrandingVO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Locale;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class MailTemplateTest {
    private final PlatformBrandingService branding = mock(PlatformBrandingService.class);
    private final MailTemplate template = new MailTemplate(branding);

    private PlatformBrandingVO brand(String name, String color) {
        return new PlatformBrandingVO(name, null, null, color, null, null, null, null, false, false);
    }

    @ParameterizedTest
    @ValueSource(strings = {"AutoWonder", "私有平台"})
    void bothMailTypesShowOnlyThePlatformNameAndTheDecorativePlane(String name) {
        String logo = "https://example.invalid/tenant-logo.png";
        when(branding.publicConfig()).thenReturn(new PlatformBrandingVO(
                name, logo, null, "#0064c8", null, null, null, null, false, false));
        for (MailContent mail : new MailContent[]{template.verification("012345", 10, Locale.CHINA),
                template.settingsTest(Locale.US)}) {
            assertThat(mail.images()).containsOnlyKeys("flight");
            assertThat(mail.html()).contains(name, "cid:flight").containsOnlyOnce("<img")
                    .doesNotContain(logo, "cid:mark");
        }
    }

    @Test
    void readsTheCurrentBrandAndKeepsTheExactCodeInBothParts() {
        when(branding.publicConfig()).thenReturn(brand("研发平台", "#7c3aed"), brand("Orbit", "#0064c8"));
        MailContent zh = template.verification("012345", 10, Locale.CHINA);
        assertThat(zh.subject()).isEqualTo("您的 研发平台 验证码是 012345");
        assertThat(zh.text()).contains("\n012345\n", "10 分钟内有效", "请勿向任何人透露验证码");
        assertThat(zh.html()).contains("验证您的身份", "012345", "10 分钟内有效", "#7c3aed", "user-select:all")
                .doesNotContain("AutoWonder", "注册", "重置密码", "登录", "<script", "onclick", "href=");
        assertThat(zh.toString()).doesNotContain("012345");

        MailContent en = template.verification("000008", 7, Locale.US);
        assertThat(en.subject()).isEqualTo("Your Orbit verification code is 000008");
        assertThat(en.text()).contains("\n000008\n", "Valid for 7 minutes", "Never share this code.");
        assertThat(en.html()).contains("Verify your identity", "000008", "Valid for 7 minutes", "#0064c8")
                .doesNotContain("研发平台", "验证码", "sign up", "password");
    }

    @Test
    void brandedDigitsNeverPrecedeTheCodeInThePlainTextPart() {
        when(branding.publicConfig()).thenReturn(brand("研发平台 202612", "#ffffff"));
        MailContent mail = template.verification("012345", 10, Locale.CHINA);
        assertThat(mail.text()).startsWith("验证您的身份").contains("\n012345\n", "研发平台 202612");
        assertThat(mail.text().indexOf("012345")).isLessThan(mail.text().indexOf("202612"));
    }

    @Test
    void keepsLightAndDarkPanelsReadableForBrightCustomColors() {
        when(branding.publicConfig()).thenReturn(brand("Orbit", "#00cc00"));
        assertThat(template.verification("012345", 10, Locale.US).html())
                .contains("color:#007b00", "color:#31d631");
    }

    @Test
    void missingDecorativeImageDoesNotPreventDelivery() {
        assertThat(MailArtwork.tinted("missing", "#0064c8")).isEmpty();
    }

    @Test
    void preservesLiteralNamesAndEscapesMarkupWithoutInterpretingItAsAFormat() {
        when(branding.publicConfig()).thenReturn(brand("A&B <b>{0} 50%</b>\r\nX: 1", "red;url(bad)"));
        MailContent mail = template.verification("000123", 10, Locale.US);
        assertThat(mail.subject()).isEqualTo("Your A&B <b>{0} 50%</b> X: 1 verification code is 000123");
        assertThat(mail.text()).contains("A&B <b>{0} 50%</b> X: 1");
        assertThat(mail.html()).contains("A&amp;B &lt;b&gt;{0} 50%&lt;/b&gt; X: 1")
                .doesNotContain("url(bad)", "<b>{0}");
    }

    @Test
    void blankPlatformNameFallsBackToTheDefaultBrand() {
        when(branding.publicConfig()).thenReturn(brand(" \t\r\n ", "#7c3aed"));
        MailContent verification = template.verification("012345", 10, Locale.CHINA);
        assertThat(verification.subject()).isEqualTo("您的 AutoWonder 验证码是 012345");
        assertThat(verification.text()).contains("AutoWonder");
        assertThat(verification.html()).contains("AutoWonder");
        assertThat(template.settingsTest(Locale.US).subject()).isEqualTo("AutoWonder Mail settings test");
    }

    @Test
    void missingPrimaryColorFallsBackToTheDefaultAccent() {
        when(branding.publicConfig()).thenReturn(
                brand("Nebula", null), brand("Nebula", PlatformBrandingService.DEFAULT_PRIMARY_COLOR));
        MailContent fallback = template.verification("012345", 10, Locale.US);
        MailContent explicit = template.verification("012345", 10, Locale.US);
        assertThat(fallback.html()).isEqualTo(explicit.html()).contains("012345");
        assertThat(fallback.text()).isEqualTo(explicit.text());
        assertThat(fallback.subject()).isEqualTo(explicit.subject());
    }

    @Test
    void omitsTheDecorativeImageWhenArtworkIsUnavailable() {
        when(branding.publicConfig()).thenReturn(brand("Nebula", "#7c3aed"));
        MailTemplate withoutArtwork = new MailTemplate(branding) {
            @Override
            Optional<byte[]> artwork(String ink) {
                return Optional.empty();
            }
        };
        MailContent verification = withoutArtwork.verification("000123", 10, Locale.US);
        assertThat(verification.images()).isEmpty();
        assertThat(verification.html()).contains("Nebula", "000123").doesNotContain("<img", "cid:flight");
        assertThat(verification.text()).contains("Nebula", "000123");
        MailContent settingsTest = withoutArtwork.settingsTest(Locale.CHINA);
        assertThat(settingsTest.images()).isEmpty();
        assertThat(settingsTest.html()).contains("Nebula").doesNotContain("<img", "cid:flight");
    }

    @Test
    void settingsTestHasItsOwnLocalizedMessageAndNoCode() {
        when(branding.publicConfig()).thenReturn(brand("星云", "#ffffff"));
        MailContent mail = template.settingsTest(Locale.CHINA);
        assertThat(mail.subject()).isEqualTo("星云 邮件配置测试");
        assertThat(mail.text()).contains("邮件配置测试", "当前收件地址已收到测试邮件").doesNotContain("验证码");
        assertThat(mail.html()).contains("邮件配置测试", "过滤规则").doesNotContain("验证码", "user-select:all");
        assertThat(template.settingsTest(Locale.US).text()).contains("Mail settings test", "mail services and filters");
    }
}
