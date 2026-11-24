package com.team1.portal.domain.messenger.client;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.Map;

@Component
public class MessengerWebhookClient {
    private final RestClient client;
    private final Channel channel;
    private final URI endpoint;

    // 배포 환경의 웹훅 중 하나를 사용하며 웹훅이 비어 있으면 발송하지 않는다.
    @Autowired
    public MessengerWebhookClient(
            @Value("${DISCORD_WEBHOOK_URL:}") String discordUrl,
            @Value("${SLACK_WEBHOOK_URL:}") String slackUrl
    ) {
        this(discordUrl, slackUrl, createHttpClient());
    }

    // 설정된 채널과 URL을 초기화하고 설정 오류에는 비밀값을 포함하지 않는다.
    MessengerWebhookClient(String discordUrl, String slackUrl, RestClient client) {
        String discord = discordUrl.strip();
        String slack = slackUrl.strip();
        if (!discord.isEmpty() && !slack.isEmpty()) {
            throw new IllegalArgumentException("Discord와 Slack 웹훅 중 하나만 설정해 주세요.");
        }

        this.client = client;
        if (!discord.isEmpty()) {
            channel = Channel.DISCORD;
            endpoint = URI.create(validateEndpoint(discord, "discord.com", "/api/webhooks/") + "?wait=true");
        } else if (!slack.isEmpty()) {
            channel = Channel.SLACK;
            endpoint = validateEndpoint(slack, "hooks.slack.com", "/services/");
        } else {
            channel = null;
            endpoint = null;
        }
    }

    // 발송 작업에서 미설정 상태를 확인해 발송 기록을 만들지 않도록 한다.
    public boolean isEnabled() {
        return channel != null;
    }

    // 응답 상태만 분류하며 응답 본문·요청 URL·HTTP 예외 메시지는 보존하지 않는다.
    public DeliveryResult send(String text) {
        if (!isEnabled()) {
            return DeliveryResult.DISABLED;
        }

        var body = switch (channel) {
            case DISCORD -> Map.of("content", text, "allowed_mentions", Map.of("parse", List.of()));
            case SLACK -> Map.of("text", text, "mrkdwn", false, "link_names", false,
                    "unfurl_links", false, "unfurl_media", false);
        };
        try {
            return client.post().uri(endpoint)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .exchange((request, response) -> {
                        var status = response.getStatusCode();
                        if (status.is2xxSuccessful()) {
                            return DeliveryResult.SENT;
                        }
                        if (status.value() == 429 || status.is5xxServerError()) {
                            return DeliveryResult.RETRYABLE_FAILURE;
                        }
                        return DeliveryResult.REJECTED;
                    });
        } catch (RestClientException exception) {
            return DeliveryResult.UNCONFIRMED;
        }
    }

    // 정해진 HTTPS 웹훅 경로만 허용하고 검증 오류에는 원문 URL을 붙이지 않는다.
    private static URI validateEndpoint(String value, String host, String pathPrefix) {
        URI uri;
        try {
            uri = URI.create(value);
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException("메신저 웹훅 URL 형식을 확인해 주세요.");
        }
        boolean legacyDiscord = "discord.com".equals(host) && "discordapp.com".equalsIgnoreCase(uri.getHost());
        if (!"https".equalsIgnoreCase(uri.getScheme())
                || (!host.equalsIgnoreCase(uri.getHost()) && !legacyDiscord)
                || uri.getPort() != -1 || uri.getUserInfo() != null || uri.getRawQuery() != null
                || uri.getRawFragment() != null || !uri.getRawPath().startsWith(pathPrefix)
                || uri.getRawPath().length() == pathPrefix.length()) {
            throw new IllegalArgumentException("메신저 웹훅 URL 형식을 확인해 주세요.");
        }
        return legacyDiscord ? URI.create("https://" + host + uri.getRawPath()) : uri;
    }

    // 제한 시간을 지정하고 리다이렉트를 따라가지 않는 전용 HTTP 클라이언트를 만든다.
    private static RestClient createHttpClient() {
        var httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(3))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        var factory = new JdkClientHttpRequestFactory(httpClient);
        factory.setReadTimeout(Duration.ofSeconds(5));
        return RestClient.builder().requestFactory(factory).build();
    }

    private enum Channel {
        DISCORD,
        SLACK
    }

    public enum DeliveryResult {
        DISABLED,
        SENT,
        RETRYABLE_FAILURE,
        REJECTED,
        UNCONFIRMED
    }
}
