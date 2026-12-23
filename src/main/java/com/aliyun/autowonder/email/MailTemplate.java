package com.aliyun.autowonder.email;

import com.aliyun.autowonder.branding.PlatformBrandingService;
import com.aliyun.autowonder.common.i18n.SystemMessages;
import org.springframework.stereotype.Component;

import java.awt.Color;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import static org.springframework.web.util.HtmlUtils.htmlEscape;

/** Only the renderer sees the literal brand. All HTML text is escaped after localization. */
@Component
class MailTemplate {
    private final PlatformBrandingService branding;

    MailTemplate(PlatformBrandingService branding) {
        this.branding = branding;
    }

    MailContent verification(String code, int minutes, Locale locale) {
        var brand = currentBrand();
        String validity = message(locale, "email.code_email.validity", minutes);
        String select = message(locale, "email.code_email.select");
        // Mail clients block clipboard scripts. Keep the entire code selectable, including via the icon.
        String panel = """
                <div class="panel" style="padding:25px 0;border-radius:12px;background:%s;text-align:center;color:%s">
                  <span title="%s" style="display:inline-block;cursor:text;-webkit-user-select:all;user-select:all;white-space:nowrap;padding-left:44px"><span
                    class="digits" dir="ltr" style="font:bold 28px/1.25 'Helvetica Neue',Arial,sans-serif;letter-spacing:.14em;vertical-align:middle">%s</span><span
                    aria-hidden="true" style="display:inline-block;vertical-align:middle;width:44px;height:44px;text-align:center;line-height:44px"><span
                    class="copy" style="display:inline-block;width:11px;height:12px;border:2px solid currentColor;border-radius:3px;vertical-align:middle;
                    box-shadow:-4px -4px 0 -2px %s,-5px -5px 0 -2px currentColor"></span></span></span>
                </div>
                <p class="secondary" style="font-size:14px;line-height:22px;text-align:center;color:#55586e;margin:14px 0 0">&#9719;&nbsp; %s</p>
                """.formatted(brand.tint(), brand.ink(), htmlEscape(select), htmlEscape(code), brand.tint(), htmlEscape(validity));
        return render(brand, locale, message(locale, "email.code_email.subject", brand.name(), code),
                message(locale, "email.code_email.heading"), message(locale, "email.code_email.intro"),
                code + "\n" + validity, panel, message(locale, "email.code_email.safety"));
    }

    MailContent settingsTest(Locale locale) {
        var brand = currentBrand();
        String receipt = message(locale, "email.settings_test.received");
        String panel = """
                <div class="panel" style="padding:20px;font-size:16px;font-weight:600;border-radius:12px;background:%s;color:%s">
                  &#10003;&nbsp; %s
                </div>
                """.formatted(brand.tint(), brand.ink(), htmlEscape(receipt));
        return render(brand, locale, message(locale, "email.settings_test.subject", brand.name()),
                message(locale, "email.settings_test.heading"), message(locale, "email.settings_test.intro"),
                receipt, panel, message(locale, "email.settings_test.delivery"));
    }

    private MailContent render(Brand brand, Locale locale, String subject, String heading, String intro,
                               String textPanel, String htmlPanel, String note) {
        String closing = message(locale, "email.footer", brand.name());
        String text = String.join("\n\n", heading, intro, textPanel, note, closing);
        Optional<byte[]> artwork = artwork(brand.ink());
        Map<String, byte[]> images = artwork.map(png -> Map.of("flight", png)).orElseGet(Map::of);
        String flight = images.isEmpty() ? "" : """
                <td class="art" width="39%"><img alt="" src="cid:flight" width="288" style="display:block;width:100%;height:auto"></td>
                """;
        String lang = locale != null && "en".equals(locale.getLanguage()) ? "en" : "zh-CN";
        String html = """
                <!doctype html>
                <html lang="%s">
                <head>
                <meta charset="utf-8">
                <meta name="viewport" content="width=device-width,initial-scale=1">
                <meta name="color-scheme" content="light dark">
                <style>
                  @media (min-width:360px) and (max-width:520px) {
                    .digits {font-size:33px!important}
                  }
                  @media (min-width:521px) {
                    .outer {padding:32px 12px!important}
                    .brand {padding-left:40px!important;font-size:26px!important}
                    .art {width:48%%!important}
                    .body {padding:34px 42px 32px!important}
                    .digits {font-size:44px!important;letter-spacing:.18em!important}
                    .note {font-size:14px!important}
                    .closing {font-size:13px!important}
                    h1 {font-size:24px!important}
                  }
                  @media (prefers-color-scheme:dark) {
                    body,.outer {background:#131419!important}
                    .card {background:#202128!important;color:#f7f7ff!important}
                    .header,.panel {background:%s!important}
                    .panel {color:%s!important}
                    .copy {box-shadow:-4px -4px 0 -2px %s,-5px -5px 0 -2px currentColor!important}
                    .secondary {color:#c5c6d3!important;border-color:#393b47!important}
                  }
                </style>
                </head>
                <body style="margin:0;background:#f4f5f9">
                <div class="outer" style="padding:18px 12px;font-family:-apple-system,BlinkMacSystemFont,'Segoe UI','PingFang SC','Microsoft YaHei',Arial,sans-serif">
                  <table class="card" role="presentation" align="center" width="100%%" cellpadding="0" cellspacing="0"
                         style="margin:auto;max-width:600px;table-layout:fixed;border-radius:18px;background:#fff;color:#19192b;box-shadow:0 4px 20px #2025400d">
                    <tr><td class="header" style="background:%s;border-radius:18px 18px 0 0">
                      <table role="presentation" width="100%%" cellpadding="0" cellspacing="0" style="table-layout:fixed">
                        <tr>
                          <td class="brand" style="padding:23px 0 23px 18px;font-size:18px;line-height:1.3;font-weight:700;letter-spacing:-.5px;overflow-wrap:anywhere;word-break:break-word">
                            %s
                          </td>
                          %s
                        </tr>
                      </table>
                    </td></tr>
                    <tr><td class="body" style="padding:26px 19px">
                      <h1 style="font-size:21px;line-height:1.45;margin:0">%s</h1>
                      <p class="secondary" style="font-size:15px;color:#55586e;margin:9px 0 24px;line-height:1.8">%s</p>
                      %s
                      <p class="secondary note" style="margin:30px 0 0;padding-top:23px;border-top:1px solid #e7e8ef;font-size:13px;line-height:1.85;color:#55586e">%s</p>
                      <p class="secondary closing" style="margin:6px 0 0;color:#717486;font-size:12px;line-height:1.7;overflow-wrap:anywhere;word-break:break-word">%s</p>
                    </td></tr>
                  </table>
                </div>
                </body></html>
                """.formatted(lang, brand.darkTint(), brand.darkInk(), brand.darkTint(),
                        brand.tint(), htmlEscape(brand.name()), flight, htmlEscape(heading),
                        htmlEscape(intro), htmlPanel, htmlEscape(note), htmlEscape(closing));
        return new MailContent(subject, text, html, images);
    }

    Optional<byte[]> artwork(String ink) {
        return MailArtwork.tinted("flight", ink);
    }

    private record Brand(String name, String ink, String tint, String darkInk, String darkTint) {}

    private Brand currentBrand() {
        var config = branding.publicConfig();
        String name = config.getPlatformName().replaceAll("[\\p{Cntrl}\\u2028\\u2029]+", " ").trim();
        if (name.isBlank()) name = PlatformBrandingService.DEFAULT_PLATFORM_NAME;
        String color = config.getPrimaryColor();
        if (color == null || !color.matches("#[a-fA-F0-9]{6}")) color = PlatformBrandingService.DEFAULT_PRIMARY_COLOR;
        Color accent = Color.decode(color);
        Color lightInk = accent;
        Color darkInk = accent;
        // Match the preview's sRGB luminance bounds even when the platform accent is very bright or dark.
        while (luminance(lightInk) > .145) lightInk = mix(lightInk, Color.BLACK, .05);
        while (luminance(darkInk) < .47) darkInk = mix(darkInk, Color.WHITE, .10);
        return new Brand(name, hex(lightInk), hex(mix(Color.WHITE, accent, .07)),
                hex(darkInk), hex(mix(new Color(0x202128), accent, .15)));
    }

    private static Color mix(Color from, Color to, double fraction) {
        return new Color((int) Math.round(from.getRed() + (to.getRed() - from.getRed()) * fraction),
                (int) Math.round(from.getGreen() + (to.getGreen() - from.getGreen()) * fraction),
                (int) Math.round(from.getBlue() + (to.getBlue() - from.getBlue()) * fraction));
    }

    private static double luminance(Color color) {
        return .2126 * linear(color.getRed()) + .7152 * linear(color.getGreen()) + .0722 * linear(color.getBlue());
    }

    private static double linear(int channel) {
        double value = channel / 255.0;
        return value <= .04045 ? value / 12.92 : Math.pow((value + .055) / 1.055, 2.4);
    }

    private static String hex(Color color) {
        return String.format(Locale.ROOT, "#%06x", color.getRGB() & 0xffffff);
    }

    private static String message(Locale locale, String key, Object... args) {
        return SystemMessages.render(key, args, key, locale);
    }
}
