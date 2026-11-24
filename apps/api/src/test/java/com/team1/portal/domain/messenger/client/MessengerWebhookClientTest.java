package com.team1.portal.domain.messenger.client;

import com.team1.portal.domain.messenger.client.MessengerWebhookClient.DeliveryResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;

class MessengerWebhookClientTest {
    private static final String DISCORD = "https://discord.com/api/webhooks/1/synthetic";
    private static final String SLACK = "https://hooks.slack.com/services/T/B/synthetic";

    private final RestClient.Builder builder = RestClient.builder();
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

    // 현재·이전 Discord 주소 모두 현재 도메인으로 전송하고 멘션을 차단한다.
    @ParameterizedTest
    @ValueSource(strings = {DISCORD, "https://discordapp.com/api/webhooks/1/synthetic"})
    void sendsDiscordMessageWithMentionsDisabled(String webhookUrl) {
        server.expect(requestTo(DISCORD + "?wait=true")).andExpect(method(HttpMethod.POST))
                .andExpect(content().json("""
                        {"content":"일일 알림 @everyone","allowed_mentions":{"parse":[]}}
                        """))
                .andRespond(withStatus(HttpStatus.OK));

        var client = new MessengerWebhookClient(webhookUrl, "", builder.build());
        assertThat(client.send("일일 알림 @everyone")).isEqualTo(DeliveryResult.SENT);
        server.verify();
    }

    // 이전 Discord 호스트를 허용해도 HTTPS와 공식 웹훅 경로 조건을 적용한다.
    @ParameterizedTest
    @ValueSource(strings = {
            "http://discordapp.com/api/webhooks/1/synthetic",
            "https://discordapp.com/example/1/synthetic",
            "https://example.com/api/webhooks/1/synthetic"
    })
    void rejectsUnsupportedDiscordWebhookAddresses(String webhookUrl) {
        assertThatThrownBy(() -> new MessengerWebhookClient(webhookUrl, "", builder.build()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("메신저 웹훅 URL 형식을 확인해 주세요.");
    }

    // Slack의 JSON 메시지는 평문으로 표시하고 요청 제한 응답은 재시도 가능한 상태로 반환한다.
    @Test
    void classifiesSlackRateLimitWithoutReturningResponseBody() {
        server.expect(requestTo(SLACK)).andExpect(method(HttpMethod.POST))
                .andExpect(content().json("""
                        {"text":"일일 알림","mrkdwn":false,"link_names":false,"unfurl_links":false,"unfurl_media":false}
                        """))
                .andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS).body("private-response"));

        var client = new MessengerWebhookClient("", SLACK, builder.build());
        assertThat(client.send("일일 알림")).isEqualTo(DeliveryResult.RETRYABLE_FAILURE);
        server.verify();
    }

    // 빈 URL은 발송을 끄고 두 채널이 모두 설정된 경우 비밀값 없이 설정 오류를 알린다.
    @Test
    void keepsChannelSelectionExplicit() {
        var client = new MessengerWebhookClient("", " ", builder.build());
        assertThat(client.send("일일 알림")).isEqualTo(DeliveryResult.DISABLED);
        assertThatThrownBy(() -> new MessengerWebhookClient(DISCORD, SLACK, builder.build()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageNotContaining("synthetic");
        server.verify();
    }
}
