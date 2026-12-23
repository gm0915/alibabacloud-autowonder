package com.aliyun.autowonder.email;

import com.aliyun.autowonder.branding.PlatformBrandingService;
import com.aliyun.autowonder.branding.dto.PlatformBrandingVO;
import org.junit.jupiter.api.Test;

import javax.mail.Multipart;
import javax.mail.Part;
import javax.mail.Session;
import javax.mail.internet.ContentType;
import javax.mail.internet.MimeMessage;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.EOFException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static java.nio.charset.StandardCharsets.US_ASCII;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SmtpMailDeliveryTest {

    @Test
    void deliversUtf8VerificationMailWithPlainTextHtmlAndInlineImages() throws Exception {
        PlatformBrandingService branding = mock(PlatformBrandingService.class);
        when(branding.publicConfig()).thenReturn(new PlatformBrandingVO(
                "AutoWonder", null, null, "#7c3aed", null, null, null, null, false, false));
        MailContent content = new MailTemplate(branding).verification("012345", 10, Locale.CHINA);

        MimeMessage message;
        try (var executor = Executors.newVirtualThreadPerTaskExecutor();
             var smtp = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            smtp.setSoTimeout(10_000);
            MailConfig config = new MailConfig();
            config.setHost(smtp.getInetAddress().getHostAddress());
            config.setPort(smtp.getLocalPort());
            config.setSecurity(MailConfig.SECURITY_NONE);
            config.setAuthMode(MailConfig.AUTH_NONE);
            config.setFromAddress("noreply@example.com");
            var received = executor.submit(() -> receive(smtp));
            new SmtpMailSender().send(config, null, "recipient@example.com", content);
            message = received.get(10, TimeUnit.SECONDS);
        }

        assertThat(message.getHeader("Subject", null)).containsIgnoringCase("=?UTF-8?");
        assertThat(message.getSubject()).isEqualTo("您的 AutoWonder 验证码是 012345");
        Map<String, String> texts = new HashMap<>();
        Set<String> imageIds = new HashSet<>();
        collectParts(message, texts, imageIds);
        assertThat(texts.get("text/plain")).contains("012345");
        String html = texts.get("text/html");
        assertThat(html).contains("验证您的身份");
        var references = Pattern.compile("cid:([^\"'\\s>)]+)").matcher(html).results()
                .map(match -> "<" + match.group(1) + ">").toList();
        assertThat(references).containsExactly("<flight>");
        assertThat(imageIds).containsExactly("<flight>");
    }

    private static void collectParts(Part part, Map<String, String> texts, Set<String> imageIds) throws Exception {
        if (part.isMimeType("multipart/*")) {
            Multipart multipart = (Multipart) part.getContent();
            for (int i = 0; i < multipart.getCount(); i++) {
                collectParts(multipart.getBodyPart(i), texts, imageIds);
            }
        } else if (part.isMimeType("text/plain") || part.isMimeType("text/html")) {
            ContentType type = new ContentType(part.getContentType());
            assertThat(type.getParameter("charset")).isEqualToIgnoringCase("UTF-8");
            texts.put(type.getBaseType().toLowerCase(Locale.ROOT), (String) part.getContent());
        } else if (part.isMimeType("image/*")) {
            assertThat(part.getDisposition()).isEqualToIgnoringCase(Part.INLINE);
            try (var stream = part.getInputStream()) {
                assertThat(stream.read()).isNotEqualTo(-1);
            }
            String[] ids = part.getHeader("Content-ID");
            assertThat(ids).hasSize(1);
            imageIds.add(ids[0]);
        }
    }

    private static MimeMessage receive(ServerSocket smtp) throws Exception {
        try (var socket = smtp.accept()) {
            socket.setSoTimeout(10_000);
            // 按字节保留 SMTP DATA，字符集和传输编码交由 JavaMail 解析。
            var in = new BufferedReader(new InputStreamReader(socket.getInputStream(), ISO_8859_1));
            var out = new PrintWriter(socket.getOutputStream(), true, US_ASCII);
            var data = new StringBuilder();
            out.printf("220 localhost\r\n");
            for (String command; (command = in.readLine()) != null; ) {
                if (command.equals("QUIT")) {
                    out.printf("221 Bye\r\n");
                    break;
                }
                if (command.equals("DATA")) {
                    out.printf("354 Send message\r\n");
                    while (true) {
                        String line = in.readLine();
                        if (line == null) throw new EOFException("Incomplete SMTP DATA");
                        if (line.equals(".")) break;
                        data.append(line.startsWith("..") ? line.substring(1) : line).append("\r\n");
                    }
                }
                out.printf("250 OK\r\n");
            }
            return new MimeMessage(Session.getInstance(new Properties()),
                    new ByteArrayInputStream(data.toString().getBytes(ISO_8859_1)));
        }
    }
}
